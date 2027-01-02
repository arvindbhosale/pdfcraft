//! pdfcraft-mobile: what the Android app asks PdfCraft to do, one process per request.
//!
//! The app ships this program inside its APK and runs it, rather than loading a library through
//! JNI: the workspace forbids `unsafe`, and a damaged PDF that exhausts memory or crashes the
//! renderer ends this process, not the app.
//!
//! ```text
//! pdfcraft-mobile info   FILE [--password-stdin]
//! pdfcraft-mobile render FILE --out PREFIX [--pages N|N-M] (--width PX | --dpi N)
//!                        [--format jpeg|png] [--quality 1-100] [--export] [--password-stdin]
//! pdfcraft-mobile filter IMAGE --out FILE --filter NAME [--turn 0-3] [--preview]
//! pdfcraft-mobile create --out FILE [--page fit|a4|letter] IMAGE...
//! pdfcraft-mobile sign   FILE --out FILE [--id FILE] [--image FILE]  (request on standard input, signing.rs)
//! pdfcraft-mobile signature PHOTO --out FILE           (the same)
//! pdfcraft-mobile new-id --out FILE                    (the same)
//! pdfcraft-mobile show-id FILE                         (the same)
//! pdfcraft-mobile merge  --out FILE PDF...             (request on standard input, tools.rs)
//! pdfcraft-mobile split  FILE --out PREFIX             (the same)
//! pdfcraft-mobile pages|protect|unprotect FILE --out FILE          (the same)
//! pdfcraft-mobile compress FILE --out FILE --quality screen|print  (the same)
//! pdfcraft-mobile text FILE --page N                   (request on standard input, edit.rs)
//! pdfcraft-mobile edit FILE --out FILE                 (the same)
//! ```
//!
//! Pages count from 0. The result is one JSON line on standard output. A failure is one JSON
//! line, `{"error": code, "message": text}`, on standard error and exit status 1.

#![deny(clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::unimplemented, clippy::todo, clippy::unreachable)]

mod edit;
mod filter;
mod signing;
mod tools;

use std::io::Read;
use std::path::Path;
use std::process::ExitCode;
use std::sync::Arc;

use craft_image_codecs::{ChannelLayout, DecodeOptions, EncodeOptions, Format, Image, Limits, PngCompression};
use filter::Filter;
use pdfcraft_create::{ImagePage, ImageResolution};
use pdfcraft_render::{OpenError, PageRenderer, RenderConfig, RenderRequest, RequestKind};
use serde_json::{Value, json};

/// Largest request read: a drawing or a long page order is the only long part, and
/// either is a few thousand numbers.
const MAX_REQUEST: u64 = 4 << 20;
/// Largest picture read: above any phone camera's full-page shot, and about 150 MB as RGB.
const MAX_PIXELS: u64 = 50_000_000;
const A4: (f64, f64) = (595.28, 841.89);
const LETTER: (f64, f64) = (612.0, 792.0);

/// A failure as the app sees it: `code` picks its own (translated) text or a password prompt.
struct Failure {
    code: &'static str,
    message: String,
}

impl Failure {
    fn new(code: &'static str, message: impl std::fmt::Display) -> Self {
        Self { code, message: message.to_string() }
    }

    fn usage(message: impl std::fmt::Display) -> Self {
        Self::new("usage", message)
    }
}

impl From<OpenError> for Failure {
    fn from(e: OpenError) -> Self {
        let code = match e {
            OpenError::NeedsPassword => "needs-password",
            OpenError::WrongPassword => "wrong-password",
            OpenError::Invalid(_) => "not-a-pdf",
            OpenError::Unsupported(_) => "unsupported",
        };
        Self::new(code, e)
    }
}

/// The command line after the command's name: operands, and options with their values.
#[derive(Default)]
struct Args {
    operands: Vec<String>,
    options: Vec<(String, String)>,
    switches: Vec<String>,
}

impl Args {
    fn parse(args: impl Iterator<Item = String>, valued: &[&str], switches: &[&str]) -> Result<Self, Failure> {
        let mut out = Self::default();
        let mut args = args;
        while let Some(a) = args.next() {
            if valued.contains(&a.as_str()) {
                let value = args.next().ok_or_else(|| Failure::usage(format!("{a} needs a value")))?;
                out.options.push((a, value));
            } else if switches.contains(&a.as_str()) {
                out.switches.push(a);
            } else if a.starts_with("--") {
                return Err(Failure::usage(format!("unknown option {a}")));
            } else {
                out.operands.push(a);
            }
        }
        Ok(out)
    }

    fn get(&self, name: &str) -> Option<&str> {
        self.options.iter().rev().find(|(n, _)| n == name).map(|(_, v)| v.as_str())
    }

    fn has(&self, name: &str) -> bool {
        self.switches.iter().any(|s| s == name)
    }

    fn required(&self, name: &str) -> Result<&str, Failure> {
        self.get(name).ok_or_else(|| Failure::usage(format!("{name} is missing")))
    }

    fn number<T: std::str::FromStr + PartialOrd + std::fmt::Display>(
        &self,
        name: &str,
        range: std::ops::RangeInclusive<T>,
    ) -> Result<Option<T>, Failure> {
        let Some(text) = self.get(name) else { return Ok(None) };
        text.parse::<T>()
            .ok()
            .filter(|v| range.contains(v))
            .map(Some)
            .ok_or_else(|| Failure::usage(format!("{name} must be between {} and {}", range.start(), range.end())))
    }

    fn only_operand(&self) -> Result<&str, Failure> {
        match self.operands.as_slice() {
            [one] => Ok(one),
            _ => Err(Failure::usage("one input file is needed")),
        }
    }
}

fn read(path: &str) -> Result<Vec<u8>, Failure> {
    std::fs::read(path).map_err(|e| Failure::new("read", e))
}

fn write(path: &str, bytes: &[u8]) -> Result<(), Failure> {
    std::fs::write(path, bytes).map_err(|e| Failure::new("write", e))
}

/// What a command reads as JSON from standard input: other processes can read a command line,
/// and a request can hold passwords.
fn request<T: serde::de::DeserializeOwned>() -> Result<T, Failure> {
    // The error's own text could quote the request, passwords included.
    serde_json::from_reader(std::io::stdin().take(MAX_REQUEST)).map_err(|_| Failure::usage("the request on standard input can't be read"))
}

/// The password travels on standard input: a command line can be read by other processes.
fn password(args: &Args) -> Result<Option<String>, Failure> {
    if !args.has("--password-stdin") {
        return Ok(None);
    }
    let mut text = String::new();
    std::io::stdin().take(4096).read_to_string(&mut text).map_err(|e| Failure::new("read", e))?;
    Ok(Some(text.trim_end_matches(['\r', '\n']).to_owned()))
}

/// A PDF with what its password opened: the renderer's password, and whether its pages may be
/// taken out as pictures.
struct Opened {
    bytes: Arc<Vec<u8>>,
    render_password: Option<String>,
    may_copy: bool,
    signatures: Vec<Value>,
}

/// The renderer takes only the user password of older files; the object layer takes either and
/// recovers the user password from the owner's. Permission bits it can't read refuse copying, as
/// in the desktop app.
fn open(path: &str, password: Option<String>, signatures: bool) -> Result<Opened, Failure> {
    let bytes = Arc::new(read(path)?);
    let doc = pdfcraft_cos::Document::open_with_password(bytes.clone(), password.as_deref()).ok();
    let recovered = doc.as_ref().and_then(|d| d.security()).and_then(|s| s.recovered_user_password()).map(|user| match std::str::from_utf8(&user) {
        Ok(text) => text.to_owned(),
        Err(_) => user.iter().map(|b| pdfcraft_cos::pdfdoc_char(*b)).collect(),
    });
    let may_copy = doc.as_ref().is_some_and(|d| d.permissions().is_none_or(|p| p.copy()));
    let signatures = doc.as_ref().filter(|_| signatures).map(signing::signatures).unwrap_or_default();
    Ok(Opened { bytes, render_password: recovered.or(password), may_copy, signatures })
}

fn info(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &[], &["--password-stdin"])?;
    let file = open(args.only_operand()?, password(&args)?, true)?;
    let info = pdfcraft_render::inspect(file.bytes, file.render_password.as_deref())?;
    let pages: Vec<Value> = info.pages.iter().map(|p| json!([p.width, p.height])).collect();
    Ok(json!({
        "pages": pages,
        "title": info.title,
        "encrypted": info.encrypted,
        "mayCopy": file.may_copy || !info.encrypted,
        "signatures": file.signatures,
    }))
}

/// `N` or `N-M`, both included.
fn page_range(text: &str) -> Option<std::ops::RangeInclusive<usize>> {
    let (first, last) = text.split_once('-').unwrap_or((text, text));
    let (first, last) = (first.parse().ok()?, last.parse().ok()?);
    (first <= last).then_some(first..=last)
}

fn render(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out", "--pages", "--width", "--dpi", "--format", "--quality"], &["--password-stdin", "--export"])?;
    let prefix = args.required("--out")?;
    let width: Option<f32> = args.number("--width", 16.0..=8192.0)?;
    let dpi: Option<f32> = args.number("--dpi", 18.0..=600.0)?;
    let quality = args.number("--quality", 1..=100)?.unwrap_or(90);
    let format = match args.get("--format") {
        None | Some("jpeg") => Format::Jpeg,
        Some("png") => Format::Png,
        Some(other) => return Err(Failure::usage(format!("unknown format {other}"))),
    };
    let export = args.has("--export");
    let file = open(args.only_operand()?, password(&args)?, false)?;
    let info = pdfcraft_render::inspect(file.bytes.clone(), file.render_password.as_deref())?;
    if export && info.encrypted && !file.may_copy {
        return Err(Failure::new("not-permitted", "the document's permissions don't allow copying its pages as images"));
    }
    let count = info.pages.len();
    let pages = match args.get("--pages") {
        Some(text) => {
            page_range(text).filter(|r| *r.end() < count).ok_or_else(|| Failure::usage(format!("--pages is outside the document's {count} pages")))?
        }
        None if count == 0 => return Err(Failure::new("not-a-pdf", "the document has no pages")),
        None => 0..=count - 1,
    };
    // What is only looked at may borrow the phone's CJK fonts; what is exported may not.
    let mut config = RenderConfig { password: file.render_password.as_deref().map(Arc::from), reject_oversize: export, ..Default::default() };
    if !export {
        config = config.on_screen();
    }
    let mut renderer = PageRenderer::new(file.bytes, config);
    let mut files = Vec::new();
    for page in pages {
        let points = info.pages.get(page).map_or(612.0, |p| p.width.max(1.0));
        let scale = match (width, dpi) {
            (Some(px), None) => px / points,
            (None, Some(dpi)) if export => export_scale(dpi, info.pages.get(page).map_or((612.0, 792.0), |p| (p.width, p.height))),
            (None, Some(dpi)) => dpi / 72.0,
            _ => return Err(Failure::usage("give one of --width and --dpi")),
        };
        let drawn = renderer.render(RenderRequest { page, kind: RequestKind::Pixels, tile: None, scale, tag: 0, preview: false });
        if let Some(e) = drawn.error {
            return Err(Failure::new("render", format!("page {}: {e}", page + 1)));
        }
        // Pages are drawn on white, so the alpha channel holds nothing.
        let rgb = drawn.rgba.as_chunks::<4>().0.iter().flat_map(|p| [p[0], p[1], p[2]]).collect();
        let path = format!("{prefix}{page}.{}", if format == Format::Png { "png" } else { "jpg" });
        write(&path, &encode(rgb, drawn.width, ChannelLayout::Rgb, format, quality, Some(scale * 72.0))?)?;
        files.push(json!({ "page": page, "path": path, "width": drawn.width, "height": drawn.height }));
    }
    Ok(json!({ "files": files }))
}

/// The scale for `dpi`, or for a poster too large to draw that finely the largest that fits. Below
/// 200 dpi the renderer's refusal stands: that would be a worse picture than was asked for.
fn export_scale(dpi: f32, (width, height): (f32, f32)) -> f32 {
    use pdfcraft_render::{MAX_PIXELS, MAX_SIDE};
    // A little under, because sizes are rounded up to whole pixels.
    let fits = 0.999 * (MAX_SIDE / width.max(height)).min((MAX_PIXELS / (width * height)).sqrt());
    (dpi / 72.0).min(fits.max(200.0 / 72.0))
}

fn encode(pixels: Vec<u8>, width: u32, layout: ChannelLayout, format: Format, quality: u8, dpi: Option<f32>) -> Result<Vec<u8>, Failure> {
    let row = (width as usize).saturating_mul(layout.channels()).max(1);
    let height = u32::try_from(pixels.len() / row).map_err(|e| Failure::new("write", e))?;
    let mut image = Image::from_u8(width, height, layout, pixels).map_err(|e| Failure::new("write", e))?;
    image.meta.dpi = dpi.map(|d| (d.round(), d.round()));
    // Colour at full resolution: halving it, as photos do, bleeds coloured ink into the paper.
    let options = EncodeOptions {
        jpeg_quality: quality,
        jpeg_chroma_subsampling: false,
        png_compression: PngCompression::Fast,
        embed_metadata: true,
        ..Default::default()
    };
    craft_image_codecs::encode(&image, format, &options).map_err(|e| Failure::new("write", e))
}

fn filter_image(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out", "--filter", "--turn"], &["--preview"])?;
    let out = args.required("--out")?;
    let name = args.required("--filter")?;
    let filter = Filter::parse(name).ok_or_else(|| Failure::usage(format!("unknown filter {name}")))?;
    let turn = args.number("--turn", 0..=3)?.unwrap_or(0);
    let options = DecodeOptions { keep_orientation: false, limits: Limits { max_pixels: MAX_PIXELS, ..Default::default() } };
    let image = craft_image_codecs::decode_with(&read(args.only_operand()?)?, &options).map_err(|e| Failure::new("not-an-image", e))?;
    let width = image.width() as usize;
    let rgb = image.converted(ChannelLayout::Rgb, craft_image_codecs::SampleType::U8).into_owned().into_data();
    let (rgb, width) = filter::rotate(rgb, width, turn);
    let filter::Picture { pixels, width, grey } = filter::apply(filter, rgb, width, args.has("--preview"));
    let layout = if grey { ChannelLayout::Gray } else { ChannelLayout::Rgb };
    let format = if Path::new(out).extension().is_some_and(|e| e == "png") { Format::Png } else { Format::Jpeg };
    let width = u32::try_from(width).map_err(|e| Failure::new("write", e))?;
    write(out, &encode(pixels, width, layout, format, 93, None)?)?;
    Ok(json!({ "path": out }))
}

fn create(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out", "--page"], &[])?;
    let out = args.required("--out")?;
    let (page, resolution) = match args.get("--page") {
        // A scan carries no real resolution. 300 dpi makes a full-page photo about paper size, and
        // is what the app exports at, so its pixels come back as they went in.
        Some("fit") => (ImagePage::Image, ImageResolution::Dpi(300.0)),
        None | Some("a4") => (ImagePage::fixed(A4, true), ImageResolution::Embedded),
        Some("letter") => (ImagePage::fixed(LETTER, true), ImageResolution::Embedded),
        Some(other) => return Err(Failure::usage(format!("unknown page size {other}"))),
    };
    let mut images = Vec::new();
    for path in &args.operands {
        let name = Path::new(path).file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        images.push((name, read(path)?));
    }
    let doc = pdfcraft_create::from_images_with(&images, resolution, page).map_err(|e| Failure::new("not-an-image", e))?;
    let bytes = pdfcraft_cos::write_full(&doc, &pdfcraft_cos::SaveOptions::default()).map_err(|e| Failure::new("write", e))?;
    // Never hand over a file that doesn't open again.
    let bytes = Arc::new(bytes);
    let pages = pdfcraft_render::inspect(bytes.clone(), None)?.pages.len();
    write(out, &bytes)?;
    Ok(json!({ "path": out, "pages": pages }))
}

fn run() -> Result<Value, Failure> {
    // Lossy, not `args()`, which panics on an argument that is not UTF-8.
    let mut args = std::env::args_os().skip(1).map(|a| a.to_string_lossy().into_owned());
    match args.next().as_deref() {
        Some("info") => info(args),
        Some("render") => render(args),
        Some("filter") => filter_image(args),
        Some("create") => create(args),
        Some("sign") => signing::sign_document(args),
        Some("signature") => signing::signature(args),
        Some("new-id") => signing::new_id(args),
        Some("show-id") => signing::show_id(args),
        Some("merge") => tools::merge(args),
        Some("split") => tools::split(args),
        Some("pages") => tools::pages(args),
        Some("compress") => tools::compress(args),
        Some("protect") => tools::protect(args),
        Some("unprotect") => tools::unprotect(args),
        Some("text") => edit::text(args),
        Some("edit") => edit::edit(args),
        _ => Err(Failure::usage(
            "the commands are info, render, filter, create, sign, signature, new-id, show-id, merge, split, pages, compress, protect, unprotect, text and edit",
        )),
    }
}

fn main() -> ExitCode {
    match run() {
        Ok(result) => {
            use std::io::Write as _;
            // The app closed the pipe: nobody is left to tell.
            if writeln!(std::io::stdout(), "{result}").is_ok() { ExitCode::SUCCESS } else { ExitCode::FAILURE }
        }
        Err(e) => {
            eprintln!("{}", json!({ "error": e.code, "message": e.message }));
            ExitCode::FAILURE
        }
    }
}
