//! Signing for the app: a drawn signature placed on a page, a certificate-based digital
//! signature, and the person's own certificate. What signing means (permissions, earlier
//! signatures, forms, incremental saving) is the engine's, the same as on the desktop.

use std::sync::Arc;

use pdfcraft_engine::sign::{self, Certificate, DigitalId, Name, PrivateKey, SignError, pkcs12};
use pdfcraft_engine::{DocId, Edit, EditError, NewAnnotation, Session, Shape, SignOptions, SignatureStatus, Style};
use serde::Deserialize;
use serde_json::{Value, json};

use crate::{Args, Failure, read, write};

/// Largest request read: the drawing is the only long part, and a long signature is a few
/// thousand points.
const MAX_REQUEST: u64 = 4 << 20;
/// Years a certificate made here lasts.
const CERTIFICATE_YEARS: u32 = 5;
/// Ink width as a part of the drawing pad's width, the desktop's Fill & Sign proportion.
const INK: f64 = 0.01;

/// `[x, y]` in the drawing pad's widths, y down.
type Strokes = Vec<Vec<[f64; 2]>>;

/// What `sign` reads as JSON from standard input: other processes can read a command line, and
/// this holds the passwords.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignRequest {
    page: usize,
    /// `[left, top, width, height]` as parts of the page as it is shown.
    place: [f64; 4],
    strokes: Option<Strokes>,
    password: Option<String>,
    id_password: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IdRequest {
    #[serde(default)]
    name: String,
    id_password: String,
}

fn request<T: serde::de::DeserializeOwned>() -> Result<T, Failure> {
    use std::io::Read as _;
    // The error's own text could quote the request, passwords included.
    serde_json::from_reader(std::io::stdin().take(MAX_REQUEST)).map_err(|_| Failure::usage("the request on standard input can't be read"))
}

impl From<EditError> for Failure {
    fn from(e: EditError) -> Self {
        let code = match e {
            EditError::NotPermitted(_) => "signing-not-allowed",
            _ => "sign",
        };
        Self::new(code, e)
    }
}

fn open_id(path: &str, password: &str) -> Result<DigitalId, Failure> {
    pkcs12::open(&read(path)?, password).map_err(|e| match e {
        SignError::WrongPassword => Failure::new("wrong-id-password", e),
        e => Failure::new("not-an-id", e),
    })
}

fn about(certificate: &Certificate) -> Value {
    json!({
        "name": certificate.display_name(),
        "issuer": certificate.issuer.display_name(),
        "expires": certificate.not_after.unix(),
    })
}

/// `new-id --out FILE`: the person's own certificate and key, locked with their password.
pub fn new_id(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let wanted: IdRequest = request()?;
    let name = wanted.name.trim();
    if name.is_empty() {
        return Err(Failure::usage("a certificate needs a name"));
    }
    if wanted.id_password.chars().count() < pkcs12::MIN_PASSWORD_CHARS {
        return Err(Failure::new("short-password", format!("the password needs at least {} characters", pkcs12::MIN_PASSWORD_CHARS)));
    }
    let made = |e: SignError| Failure::new("sign", e);
    let now = Session::new().now_secs();
    let key = PrivateKey::generate_rsa(2048).map_err(made)?;
    let serial = sign::DigestAlg::Sha256.digest(&[name.as_bytes(), &now.to_be_bytes()]);
    let certificate = Certificate::self_signed(
        &Name::build(name, "", "", "", ""),
        &key,
        sign::Time::from_unix(now),
        CERTIFICATE_YEARS,
        serial.get(..8).unwrap_or(&serial),
    )
    .map_err(made)?;
    let id = DigitalId { key, certificate, chain: Vec::new(), friendly_name: Some(name.to_owned()) };
    let file = pkcs12::write(&id, &wanted.id_password).map_err(made)?;
    write(out, &file)?;
    // Never hand over an identity its password doesn't open.
    Ok(about(&open_id(out, &wanted.id_password)?.certificate))
}

/// `show-id FILE`: whose certificate this is; checks the password.
pub fn show_id(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &[], &[])?;
    let wanted: IdRequest = request()?;
    Ok(about(&open_id(args.only_operand()?, &wanted.id_password)?.certificate))
}

/// The drawing's `[left, top, right, bottom]`, or None when there is nothing to draw.
fn extent(strokes: &Strokes) -> Option<[f64; 4]> {
    let mut points = strokes.iter().flatten().peekable();
    points.peek()?;
    let b = points.fold([f64::MAX, f64::MAX, f64::MIN, f64::MIN], |b, p| [b[0].min(p[0]), b[1].min(p[1]), b[2].max(p[0]), b[3].max(p[1])]);
    b.iter().all(|v| v.is_finite()).then_some(b)
}

/// `sign FILE --out FILE [--id FILE]`: with an identity a digital signature, showing the drawing
/// if there is one; without, the drawing alone as ink on the page.
pub fn sign_document(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out", "--id"], &[])?;
    let out = args.required("--out")?;
    let wanted: SignRequest = request()?;
    let mut session = Session::new();
    let password = wanted.password.as_deref();
    let doc = session.open("document.pdf", None, Arc::new(read(args.only_operand()?)?), password)?;
    let open = session.get(doc).ok_or(EditError::NoDocument)?;
    let page = open.info.pages.get(wanted.page).ok_or_else(|| Failure::usage("the document has no such page"))?.clone();
    let [left, top, width, height] = wanted.place;
    if !(wanted.place.iter().all(|v| (0.0..=1.0).contains(v)) && left + width <= 1.001 && top + height <= 1.001) {
        return Err(Failure::usage("the signature has to be on the page"));
    }
    let (page_width, page_height) = (f64::from(page.width), f64::from(page.height));
    let shown = [left * page_width, top * page_height, width * page_width, height * page_height];
    if shown[2] < 8.0 || shown[3] < 4.0 {
        return Err(Failure::usage("the signature is too small"));
    }
    let drawing = match &wanted.strokes {
        Some(strokes) => Some((strokes, extent(strokes).ok_or_else(|| Failure::usage("the drawing is empty"))?)),
        None => None,
    };

    let signed = if let Some(id) = args.get("--id") {
        let id = open_id(id, wanted.id_password.as_deref().unwrap_or_default())?;
        if !id.certificate.valid_at(sign::Time::from_unix(session.now_secs())) {
            return Err(Failure::new("id-expired", "the certificate is not valid today"));
        }
        let (a, b) = (page.view_to_user_f64(shown[0], shown[1]), page.view_to_user_f64(shown[0] + shown[2], shown[1] + shown[3]));
        let options = SignOptions {
            page: wanted.page,
            rect: Some([a[0].min(b[0]), a[1].min(b[1]), a[0].max(b[0]), a[1].max(b[1])]),
            graphic: drawing.map(|(strokes, _)| sign::Graphic::Strokes(strokes.iter().map(|s| s.iter().map(|p| [p[0], -p[1]]).collect()).collect())),
            ..SignOptions::default()
        };
        session.sign(doc, &id, options)?
    } else {
        let (strokes, [x0, y0, x1, y1]) = drawing.ok_or_else(|| Failure::usage("draw a signature or give a certificate"))?;
        if open.is_signed() {
            return Err(Failure::new("already-signed", "adding ink would change what was digitally signed"));
        }
        // As large as fits the place, in its middle, with room for the ink's own width.
        let scale = (shown[2] / (x1 - x0 + INK)).min(shown[3] / (y1 - y0 + INK));
        let (dx, dy) = (shown[0] + shown[2] / 2.0 - (x0 + x1) / 2.0 * scale, shown[1] + shown[3] / 2.0 - (y0 + y1) / 2.0 * scale);
        let placed = strokes.iter().map(|s| s.iter().map(|p| page.view_to_user_f64(p[0] * scale + dx, p[1] * scale + dy)).collect()).collect();
        let shape = Shape::Signature { strokes: placed };
        let style = Style { width: (scale * INK).clamp(0.5, 6.0), ..Style::default_for(&shape) };
        let ink = NewAnnotation { page: wanted.page, shape, style, contents: String::new(), author: String::new() };
        session.apply(doc, Edit::AddAnnotation(ink))?;
        session.save_bytes(doc)?
    };
    check(&mut session, doc, signed.clone(), password, args.get("--id").is_some())?;
    write(out, &signed)?;
    Ok(json!({ "path": out }))
}

/// Never hand over a file that doesn't open again, or whose new signature or an earlier one
/// doesn't hold.
fn check(session: &mut Session, before: DocId, signed: Arc<Vec<u8>>, password: Option<&str>, digital: bool) -> Result<(), Failure> {
    let state = |session: &Session, id: DocId| {
        let list = session.get(id).map(|d| d.signatures.iter().filter(|s| s.signed).map(|s| s.status).collect::<Vec<_>>()).unwrap_or_default();
        (list.len(), list.iter().filter(|s| **s == SignatureStatus::Invalid).count())
    };
    let (count, broken) = state(session, before);
    let again = session.open("signed.pdf", None, signed, password)?;
    if state(session, again) != (count + usize::from(digital), broken) {
        return Err(Failure::new("sign", "the signed document did not pass its own check"));
    }
    Ok(())
}

/// The signatures a document holds, for `info`: who signed, and whether what they signed still
/// stands. Who a signer really is isn't known: the app trusts no certificate by itself.
pub fn signatures(doc: &pdfcraft_cos::Document) -> Vec<Value> {
    sign::signatures(doc, doc.bytes(), &sign::TrustStore::default())
        .iter()
        .filter(|s| s.signed && !s.doc_timestamp)
        .map(|s| json!({ "signer": s.signer, "intact": s.status != SignatureStatus::Invalid }))
        .collect()
}
