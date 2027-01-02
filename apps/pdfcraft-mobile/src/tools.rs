//! The app's PDF tools: merge, split, rearrange pages, compress, and set or remove a password.
//! Each writes new files and leaves its input alone. The work, and what a document's permissions
//! and signatures allow, is the engine's, the same as on the desktop.

use std::sync::Arc;

use pdfcraft_engine::{DocId, Edit, EditError, Protection, Session, SourceProblem, combine_source_check, optimize::ReduceQuality};
use serde::Deserialize;
use serde_json::{Value, json};

use crate::{Args, Failure, read, request, write};

/// What the commands below read as JSON from standard input.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ToolRequest {
    password: Option<String>,
    /// `protect`: the password the copy will ask for.
    new_password: Option<String>,
    /// `pages`: the copy's pages in order, each `[page, quarter turns to the right]`.
    pages: Option<Vec<(usize, u8)>>,
    /// `split`: `[first, last]` of each part, both included.
    parts: Option<Vec<(usize, usize)>>,
    /// `merge`: the names shown for the files, which become bookmarks.
    names: Option<Vec<String>>,
}

pub(crate) fn refused(e: EditError) -> Failure {
    let code = match e {
        EditError::NotPermitted(_) => "change-not-allowed",
        EditError::Signed | EditError::SignedRewrite(_) => "signed",
        _ => "tool",
    };
    Failure::new(code, e)
}

pub(crate) struct Source {
    pub session: Session,
    pub doc: DocId,
    pub pages: usize,
    size: usize,
}

pub(crate) fn open(args: &Args, password: Option<&str>) -> Result<Source, Failure> {
    let bytes = Arc::new(read(args.only_operand()?)?);
    let (mut session, size) = (Session::new(), bytes.len());
    let doc = session.open("document.pdf", None, bytes, password)?;
    let pages = session.get(doc).map_or(0, |d| d.info.pages.len());
    Ok(Source { session, doc, pages, size })
}

impl Source {
    pub fn refuse_signed(&self) -> Result<(), Failure> {
        if self.session.get(self.doc).is_some_and(|d| d.is_signed()) { Err(refused(EditError::Signed)) } else { Ok(()) }
    }
}

/// Never hand over a file that doesn't open again with the pages it should have.
pub(crate) fn finish(out: &str, bytes: &Arc<Vec<u8>>, password: Option<&str>, pages: usize) -> Result<Value, Failure> {
    let mut session = Session::new();
    let again = session.open("result.pdf", None, bytes.clone(), password)?;
    let found = session.get(again).map_or(0, |d| d.info.pages.len());
    if found != pages {
        return Err(Failure::new("tool", format!("the result has {found} pages instead of {pages}")));
    }
    write(out, bytes)?;
    Ok(json!({ "path": out, "pages": pages, "size": bytes.len() }))
}

/// `merge --out FILE PDF...`: one document with every file's pages, in this order. A failure's
/// message is the name of the file that can't be used.
pub fn merge(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let names = request::<ToolRequest>()?.names.unwrap_or_default();
    if args.operands.len() < 2 || names.len() != args.operands.len() {
        return Err(Failure::usage("merging needs two or more files and a name for each"));
    }
    let (mut sources, mut pages) = (Vec::new(), 0);
    for (path, name) in args.operands.iter().zip(names) {
        let bytes = Arc::new(read(path)?);
        combine_source_check(&bytes, None).map_err(|problem| {
            let code = match problem {
                SourceProblem::Password | SourceProblem::WrongPassword => "merge-protected",
                SourceProblem::NotPermitted => "merge-not-allowed",
                SourceProblem::Unreadable(_) => "merge-unreadable",
            };
            Failure::new(code, &name)
        })?;
        pages += pdfcraft_render::inspect(bytes.clone(), None)?.pages.len();
        sources.push((name, bytes, None));
    }
    let merged = Session::new().combine_unlocked(&sources, &[]).map_err(refused)?;
    finish(out, &merged, None, pages)
}

/// `split FILE --out PREFIX`: a new document for each of the parts, numbered from 0.
pub fn split(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let prefix = args.required("--out")?;
    let wanted: ToolRequest = request()?;
    let source = open(&args, wanted.password.as_deref())?;
    let parts = wanted.parts.unwrap_or_default();
    if parts.is_empty() || parts.iter().any(|(first, last)| first > last || *last >= source.pages) {
        return Err(Failure::usage(format!("the parts must be inside the document's {} pages", source.pages)));
    }
    let mut files = Vec::new();
    for (i, (first, last)) in parts.into_iter().enumerate() {
        let pages: Vec<usize> = (first..=last).collect();
        let part = source.session.extract(source.doc, &pages).map_err(refused)?;
        files.push(finish(&format!("{prefix}{i}.pdf"), &part, None, pages.len())?);
    }
    Ok(json!({ "files": files }))
}

/// The edits that turn a document of `count` pages into `wanted`.
fn rearrangement(count: usize, wanted: &[(usize, u8)]) -> Option<Vec<Edit>> {
    let mut kept = vec![false; count];
    for (page, turns) in wanted {
        let seen = kept.get_mut(*page)?;
        if *turns > 3 || std::mem::replace(seen, true) {
            return None;
        }
    }
    if wanted.is_empty() {
        return None;
    }
    let mut edits = Vec::new();
    for turns in 1..=3 {
        let pages: Vec<usize> = wanted.iter().filter(|(_, t)| *t == turns).map(|(p, _)| *p).collect();
        if !pages.is_empty() {
            edits.push(Edit::RotatePages { pages, degrees: i64::from(turns) * 90 });
        }
    }
    let removed: Vec<usize> = (0..count).filter(|p| !kept.get(*p).is_some_and(|k| *k)).collect();
    if !removed.is_empty() {
        edits.push(Edit::DeletePages { pages: removed });
    }
    let mut now: Vec<usize> = (0..count).filter(|p| kept.get(*p).is_some_and(|k| *k)).collect();
    for (to, (page, _)) in wanted.iter().enumerate() {
        let from = now.iter().position(|p| p == page)?;
        if from != to {
            let moved = now.remove(from);
            now.insert(to, moved);
            edits.push(Edit::MovePages { pages: vec![from], to });
        }
    }
    Some(edits)
}

/// `pages FILE --out FILE`: a copy with its pages chosen, ordered and turned. It keeps the
/// document's password. Removed pages are gone from the file, not only hidden.
pub fn pages(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let wanted: ToolRequest = request()?;
    let mut source = open(&args, wanted.password.as_deref())?;
    source.refuse_signed()?;
    let order = wanted.pages.unwrap_or_default();
    let edits = rearrangement(source.pages, &order)
        .ok_or_else(|| Failure::usage(format!("the new order must use the document's {} pages, each at most once", source.pages)))?;
    if !edits.is_empty() {
        source.session.apply(source.doc, Edit::Batch { label: "Pages".into(), edits }).map_err(refused)?;
    }
    let bytes = source.session.save_full_bytes(source.doc).map_err(refused)?;
    finish(out, &bytes, wanted.password.as_deref(), order.len())
}

/// `compress FILE --out FILE --quality screen|print`: a smaller copy, or `not-smaller`. It keeps
/// the document's password.
pub fn compress(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out", "--quality"], &[])?;
    let out = args.required("--out")?;
    let quality = ReduceQuality::from_name(args.required("--quality")?).ok_or_else(|| Failure::usage("--quality is screen or print"))?;
    let password = request::<ToolRequest>()?.password;
    let source = open(&args, password.as_deref())?;
    let (bytes, _) = source.session.optimized_bytes(source.doc, &quality.settings(), &[]).map_err(refused)?;
    if bytes.len() >= source.size {
        return Err(Failure::new("not-smaller", "the document is already as small as this makes it"));
    }
    finish(out, &bytes, password.as_deref(), source.pages)
}

/// `protect FILE --out FILE`: a copy that opens only with the new password.
pub fn protect(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let wanted: ToolRequest = request()?;
    let new = wanted.new_password.filter(|p| !p.is_empty()).ok_or_else(|| Failure::usage("a new password is needed"))?;
    let mut source = open(&args, wanted.password.as_deref())?;
    source.refuse_signed()?;
    let protection = Protection { open_password: Some(new.clone()), ..Protection::default() };
    source.session.apply(source.doc, Edit::Protect(protection)).map_err(refused)?;
    let bytes = source.session.save_bytes(source.doc).map_err(refused)?;
    // It must open with the password, and only with it.
    if pdfcraft_cos::Document::open(bytes.clone()).is_ok() {
        return Err(Failure::new("tool", "the copy would open without its password"));
    }
    finish(out, &bytes, Some(&new), source.pages)
}

/// `unprotect FILE --out FILE`: a copy that opens without a password.
pub fn unprotect(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let wanted: ToolRequest = request()?;
    let mut source = open(&args, wanted.password.as_deref())?;
    source.refuse_signed()?;
    source.session.apply(source.doc, Edit::RemoveProtection).map_err(refused)?;
    let bytes = source.session.save_bytes(source.doc).map_err(refused)?;
    finish(out, &bytes, None, source.pages)
}
