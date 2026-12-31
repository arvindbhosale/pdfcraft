//! Editing a page: change or remove its text, write new text, draw, highlight and erase.
//!
//! Places on a page are parts of its width and height as it is shown, from the top left.

use std::sync::Arc;

use pdfcraft_engine::{AddedText, BlockStyle, Edit, EditError, NewAnnotation, Shape, Style, TextBlock, first_undrawable};
use pdfcraft_render::PageInfo;
use serde::Deserialize;
use serde_json::{Value, json};

use crate::tools::{Source, finish, open, refused};
use crate::{Args, Failure, request};

type Colour = [f64; 3];

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EditRequest {
    password: Option<String>,
    #[serde(default)]
    changes: Vec<Change>,
}

#[derive(Deserialize)]
struct Change {
    page: usize,
    #[serde(flatten)]
    what: What,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", tag = "type")]
enum What {
    /// New text whose first line starts at `at`; it wraps at the page's right edge.
    Write { at: [f64; 2], text: String, size: f64, color: Colour, bold: bool },
    /// Paragraph `block` of `text`'s answer, which read `was`, says `text` instead; empty removes
    /// it. Without a size or colour it keeps its own.
    Retype { block: usize, was: String, text: String, size: Option<f64>, color: Option<Colour> },
    /// Ink, `width` points wide; `highlight` lets the page show through.
    Draw { strokes: Vec<Vec<[f64; 2]>>, width: f64, color: Colour, highlight: bool },
    /// Take away what is inside `[left, top, right, bottom]` for good, leaving `color`.
    Erase { rect: [f64; 4], color: Colour },
}

/// Room left between new text and the page's edge, in points.
const MARGIN: f64 = 12.0;

fn on_page(points: &[f64]) -> Result<(), Failure> {
    if points.iter().all(|v| (0.0..=1.0).contains(v)) { Ok(()) } else { Err(Failure::usage("the change has to be on the page")) }
}

fn colour(c: Colour) -> Result<Colour, Failure> {
    if c.iter().all(|v| (0.0..=1.0).contains(v)) { Ok(c) } else { Err(Failure::usage("a colour is three numbers from 0 to 1")) }
}

fn size(points: f64) -> Result<f64, Failure> {
    if (1.0..=400.0).contains(&points) { Ok(points) } else { Err(Failure::usage("a size is from 1 to 400 points")) }
}

impl Source {
    fn page(&self, page: usize) -> Result<PageInfo, Failure> {
        let doc = self.session.get(self.doc).ok_or_else(|| refused(EditError::NoDocument))?;
        doc.info.pages.get(page).cloned().ok_or_else(|| Failure::usage("the document has no such page"))
    }

    fn apply(&mut self, edit: Edit) -> Result<(), Failure> {
        self.session.apply(self.doc, edit).map(drop).map_err(refused)
    }

    /// The page's paragraphs, those drawn inside grouped artwork included.
    fn paragraphs(&mut self, page: usize) -> Result<Vec<TextBlock>, Failure> {
        match self.apply(Edit::PrepareText { page }) {
            // A page without such text says so as an error; it is as ready as it can be.
            Ok(()) => {}
            Err(e) if e.code == "tool" => {}
            Err(e) => return Err(e),
        }
        Ok(self.session.get(self.doc).map(|d| d.text_blocks(page)).unwrap_or_default())
    }

    /// How many of the page's pictures reach outside `rect`.
    fn pictures_beyond(&self, page: usize, [left, top, right, bottom]: [f64; 4], user: &impl Fn([f64; 2]) -> [f64; 2]) -> usize {
        let ([ax, ay], [bx, by]) = (user([left, top]), user([right, bottom]));
        let area = [ax.min(bx), ay.min(by), ax.max(bx), ay.max(by)];
        let inside = |r: [f64; 4]| r[0] >= area[0] && r[1] >= area[1] && r[2] <= area[2] && r[3] <= area[3];
        self.session.get(self.doc).map_or(0, |d| d.page_images(page).iter().filter(|i| !i.is_form && !inside(i.rect)).count())
    }

    fn change(&mut self, Change { page, what }: Change) -> Result<(), Failure> {
        let info = self.page(page)?;
        let (width, height) = (f64::from(info.width), f64::from(info.height));
        let user = |[x, y]: [f64; 2]| info.view_to_user_f64(x * width, y * height);
        match what {
            What::Write { at, text, size: points, color, bold } => {
                on_page(&at)?;
                // The text's box is measured from the bottom left of the page as shown.
                let (left, top) = (at[0] * width, height - at[1] * height);
                let right = (width - MARGIN).max(left + 2.0 * points);
                let text = AddedText {
                    rect: [left, top - points, right, top],
                    text,
                    size: size(points)?,
                    color: colour(color)?,
                    bold,
                    ..AddedText::default()
                };
                if text.text.trim().is_empty() {
                    return Err(Failure::usage("there is no text to write"));
                }
                if let Some(c) = first_undrawable(&text) {
                    return Err(Failure::new("no-letter", c));
                }
                self.apply(Edit::AddText { page, text })
            }
            What::Retype { block, was, text, size: points, color } => {
                let paragraphs = self.paragraphs(page)?;
                if paragraphs.get(block).is_none_or(|b| b.editor_text != was) {
                    return Err(Failure::new("tool", "the text to change is no longer there"));
                }
                let style = BlockStyle { size: points.map(size).transpose()?, color: color.map(colour).transpose()?, ..BlockStyle::default() };
                let missing = first_undrawable(&AddedText { text: text.clone(), ..AddedText::default() });
                // The document's own font can have a letter that the app's fonts lack.
                self.apply(Edit::EditTextBlock { page, block, text, style }).map_err(|e| match missing {
                    Some(c) if e.code == "tool" => Failure::new("no-letter", c),
                    _ => e,
                })
            }
            What::Draw { strokes, width: line, color, highlight } => {
                for point in strokes.iter().flatten() {
                    on_page(point)?;
                }
                if strokes.iter().all(Vec::is_empty) || !(0.1..=100.0).contains(&line) {
                    return Err(Failure::usage("a drawing needs points, and a width from 0.1 to 100 points"));
                }
                let strokes = strokes.into_iter().filter(|s| !s.is_empty()).map(|s| s.into_iter().map(user).collect()).collect();
                let shape = if highlight { Shape::FreehandHighlight { strokes } } else { Shape::Ink { strokes } };
                let style = Style { width: line, color: colour(color)?, ..Style::default_for(&shape) };
                self.apply(Edit::AddAnnotation(NewAnnotation { page, shape, style, contents: String::new(), author: String::new() }))
            }
            What::Erase { rect, color } => {
                on_page(&rect)?;
                let [left, top, right, bottom] = rect;
                if left >= right || top >= bottom {
                    return Err(Failure::usage("the area to erase is empty"));
                }
                // Someone else's marks would be carried out with ours.
                if self.session.get(self.doc).is_some_and(|d| d.redaction_marks() > 0) {
                    return Err(Failure::new("marked", "the document has redaction marks that were never applied"));
                }
                let before = self.pictures_beyond(page, rect, &user);
                let corners = [[left, top], [right, top], [left, bottom], [right, bottom]].map(user);
                let [[ax, ay], [bx, by], [cx, cy], [dx, dy]] = corners;
                let shape = Shape::Redact { quads: vec![[ax, ay, bx, by, cx, cy, dx, dy]], overlay: String::new(), look: Default::default() };
                let style = Style { fill: Some(colour(color)?), ..Style::default_for(&shape) };
                self.apply(Edit::AddAnnotation(NewAnnotation { page, shape, style, contents: String::new(), author: String::new() }))?;
                self.apply(Edit::ApplyRedactions { pages: Some(vec![page]) })?;
                // Where the engine can't clear part of a picture it removes all of it, which is
                // right for a secret but not for a smudge on a scan.
                if self.pictures_beyond(page, rect, &user) < before {
                    return Err(Failure::new("whole-picture", "the picture there can only be removed whole"));
                }
                Ok(())
            }
        }
    }
}

/// A document that takes changes, or why it doesn't.
fn open_to_change(args: &Args, password: Option<&str>) -> Result<Source, Failure> {
    let source = open(args, password)?;
    source.refuse_signed()?;
    if source.session.get(source.doc).is_some_and(|d| d.allows_modification()) {
        Ok(source)
    } else {
        Err(refused(EditError::NotPermitted("changes to the document")))
    }
}

/// `edit FILE --out FILE`: a copy with the changes made, in order. It keeps the document's
/// password. What was erased or retyped is gone from the file, not only hidden.
pub fn edit(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let wanted: EditRequest = request()?;
    let mut source = open_to_change(&args, wanted.password.as_deref())?;
    for change in wanted.changes {
        source.change(change)?;
    }
    let bytes: Arc<Vec<u8>> = source.session.save_full_bytes(source.doc).map_err(refused)?;
    finish(out, &bytes, wanted.password.as_deref(), source.pages)
}

/// `text FILE --page N`: the paragraphs that can be changed, by their number for `retype`.
pub fn text(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--page"], &[])?;
    let page = args.number("--page", 0..=usize::MAX)?.ok_or_else(|| Failure::usage("--page is missing"))?;
    let wanted: EditRequest = request()?;
    let mut source = open_to_change(&args, wanted.password.as_deref())?;
    let info = source.page(page)?;
    let paragraphs: Vec<Value> = source
        .paragraphs(page)?
        .iter()
        .enumerate()
        .filter(|(_, b)| !b.clips && !b.editor_text.trim().is_empty())
        .map(|(i, b)| {
            let [x0, y0, x1, y1] = b.rect.map(|v| v as f32);
            let (p, q) = (info.user_to_view(x0, y0), info.user_to_view(x1, y1));
            let part = |v: f32, of: f32| (v / of.max(1.0)).clamp(0.0, 1.0);
            json!({
                "block": i,
                "text": b.editor_text,
                "size": b.size,
                "color": b.color,
                "rect": [part(p[0].min(q[0]), info.width), part(p[1].min(q[1]), info.height), part(p[0].max(q[0]), info.width), part(p[1].max(q[1]), info.height)],
            })
        })
        .collect();
    Ok(json!({ "paragraphs": paragraphs }))
}
