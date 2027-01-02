//! Signing for the app: a drawn, photographed or typed signature placed on a page, a
//! certificate-based digital signature, and the person's own certificate. What signing means (permissions, earlier
//! signatures, forms, incremental saving) is the engine's, the same as on the desktop.

use std::sync::Arc;

use craft_image_codecs::{DecodeOptions, Limits};
use pdfcraft_engine::sign::{self, Certificate, DigitalId, Name, PrivateKey, SignError, pkcs12};
use pdfcraft_engine::signature_scan::{DEFAULT_SENSITIVITY, SCAN_MAX_SIDE};
use pdfcraft_engine::{
    DocId, Edit, EditError, MarkFile, NewAnnotation, PhotoRect, ScanError, Session, Shape, SignOptions, SignatureImage, SignaturePhoto,
    SignatureStatus, Style,
};
use serde::Deserialize;
use serde_json::{Value, json};

use crate::{Args, Failure, read, request, write};

/// Years a certificate made here lasts.
const CERTIFICATE_YEARS: u32 = 5;
/// Ink width as a part of the drawing pad's width, the desktop's Fill & Sign proportion.
const INK: f64 = 0.01;
/// Largest picture a signature is taken from; the app sends smaller ones.
const MAX_PICTURE: u64 = 4 << 20;
/// Most pixels of a picture used as it is: plenty for a stamp, and a PNG of it stays small.
const MAX_KEPT: usize = 1_000_000;

/// `[x, y]` in the drawing pad's widths, y down.
type Strokes = Vec<Vec<[f64; 2]>>;

/// What `sign` reads as JSON from standard input.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignRequest {
    page: usize,
    /// `[left, top, width, height]` as parts of the page as it is shown.
    place: [f64; 4],
    strokes: Option<Strokes>,
    /// Red, green and blue from 0 to 1. Without it a drawing is black and a picture keeps its own.
    color: Option<[f64; 3]>,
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

/// What `signature` reads as JSON from standard input.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PhotoRequest {
    /// Quarter turns clockwise, made before `frame` is taken.
    #[serde(default)]
    turn: u8,
    /// `[left, top, right, bottom]` as parts of the turned photo. Without it the signature is looked for.
    frame: Option<[f64; 4]>,
    /// How faint ink may be, 0 to 100.
    sensitivity: Option<u8>,
    /// Use the framed picture as it is, paper and all: a stamp or a logo.
    #[serde(default)]
    keep: bool,
}

/// Straight RGBA pixels, rows from the top.
struct Pixels {
    width: usize,
    rgba: Vec<[u8; 4]>,
}

impl Pixels {
    fn read(path: &str) -> Result<Self, Failure> {
        let options = DecodeOptions { keep_orientation: false, limits: Limits { max_pixels: MAX_PICTURE, ..Default::default() } };
        let image = craft_image_codecs::decode_with(&read(path)?, &options).map_err(|e| Failure::new("not-an-image", e))?;
        Ok(Self { width: image.width() as usize, rgba: image.to_rgba8().as_chunks::<4>().0.to_vec() })
    }

    fn height(&self) -> usize {
        self.rgba.len() / self.width.max(1)
    }

    fn sides(&self) -> Result<(u32, u32), Failure> {
        let side = |v: usize| u32::try_from(v).map_err(|e| Failure::new("not-an-image", e));
        Ok((side(self.width)?, side(self.height())?))
    }

    /// Put together a picture `width` wide from what `at(x, y)` gives.
    fn build(width: usize, height: usize, at: impl Fn(usize, usize) -> [u8; 4]) -> Self {
        Self { width, rgba: (0..height).flat_map(|y| (0..width).map(move |x| (x, y))).map(|(x, y)| at(x, y)).collect() }
    }

    fn at(&self, x: usize, y: usize) -> [u8; 4] {
        self.rgba.get(y * self.width + x).copied().unwrap_or_default()
    }

    /// Turned a quarter clockwise.
    fn turned(&self) -> Self {
        let (width, height) = (self.width, self.height());
        Self::build(height, width, |x, y| self.at(y, height - 1 - x))
    }

    /// The part in `frame`, made smaller by a whole number where it has more than `most` pixels.
    fn part(&self, frame: PhotoRect, most: usize) -> Self {
        let [left, top, width, height] = [frame.x, frame.y, frame.width, frame.height].map(|v| v as usize);
        let step = ((width * height) as f64 / most as f64).sqrt().ceil().max(1.0) as usize;
        Self::build((width / step).max(1), (height / step).max(1), |x, y| {
            let (mut sum, mut alpha, mut count) = ([0u32; 3], 0u32, 0u32);
            for (dx, dy) in (0..step.min(height)).flat_map(|dy| (0..step.min(width)).map(move |dx| (dx, dy))) {
                let [r, g, b, a] = self.at(left + x * step + dx, top + y * step + dy);
                // Clear pixels have no colour to add.
                sum = [sum[0] + u32::from(r) * u32::from(a), sum[1] + u32::from(g) * u32::from(a), sum[2] + u32::from(b) * u32::from(a)];
                alpha += u32::from(a);
                count += 1;
            }
            let [r, g, b] = sum.map(|v| (v / alpha.max(1)) as u8);
            [r, g, b, (alpha / count.max(1)) as u8]
        })
    }

    /// As it looks on white paper.
    fn on_paper(&self) -> Vec<u8> {
        let over = |v: u8, a: u8| ((u32::from(v) * u32::from(a) + 255 * (255 - u32::from(a)) + 127) / 255) as u8;
        self.rgba.iter().flat_map(|[r, g, b, a]| [over(*r, *a), over(*g, *a), over(*b, *a)]).collect()
    }
}

fn scan_failure(e: ScanError) -> Failure {
    Failure::new(if matches!(e, ScanError::NoInk) { "no-ink" } else { "not-an-image" }, e)
}

/// `signature PHOTO --out FILE`: the signature in a photo as a PNG, trimmed and without the
/// paper. The answer holds the turn and frame that were used, for the person to correct; where
/// no ink is found it has no `path` and nothing is written.
pub fn signature(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out"], &[])?;
    let out = args.required("--out")?;
    let wanted: PhotoRequest = request()?;
    let mut picture = Pixels::read(args.only_operand()?)?;
    let mut turn = wanted.turn % 4;
    for _ in 0..turn {
        picture = picture.turned();
    }
    let (width, height) = picture.sides()?;
    let mut photo = SignaturePhoto::from_pixels(width, height, picture.on_paper()).map_err(scan_failure)?;
    let frame = match wanted.frame {
        Some(f) if f.iter().all(|v| (0.0..=1.0).contains(v)) && f[0] < f[2] && f[1] < f[3] => {
            let at = |part: f64, of: u32| (part * f64::from(of)).round() as u32;
            let (x, y) = (at(f[0], width), at(f[1], height));
            PhotoRect { x, y, width: at(f[2], width).saturating_sub(x), height: at(f[3], height).saturating_sub(y) }.clamped(width, height)
        }
        Some(_) => return Err(Failure::usage("the frame has to be on the photo")),
        None => {
            // One photographed sideways is turned upright, which is a quarter to the left.
            if photo.detect().is_some_and(|f| f.height > f.width.saturating_mul(2)) {
                turn = (turn + 3) % 4;
                picture = picture.turned().turned().turned();
            }
            photo.auto_frame()
        }
    };
    let (width, height) = picture.sides()?;
    let part = |v: u32, of: u32| f64::from(v) / f64::from(of.max(1));
    let edges = [part(frame.x, width), part(frame.y, height), part(frame.x + frame.width, width), part(frame.y + frame.height, height)];
    let mut answer = json!({ "turn": turn, "frame": edges });
    let found = if wanted.keep {
        picture.part(frame, MAX_KEPT)
    } else {
        match photo.scan(frame, wanted.sensitivity.unwrap_or(DEFAULT_SENSITIVITY), SCAN_MAX_SIDE) {
            Ok(ink) => Pixels { width: ink.size()[0], rgba: ink.rgba().as_chunks::<4>().0.to_vec() },
            Err(ScanError::NoInk) => return Ok(answer),
            Err(e) => return Err(scan_failure(e)),
        }
    };
    let (width, height) = found.sides()?;
    let image = SignatureImage::from_rgba(width, height, found.rgba.into_flattened()).map_err(|e| Failure::new("not-an-image", e))?;
    write(out, image.bytes())?;
    if let Some(answer) = answer.as_object_mut() {
        answer.extend([("path".to_owned(), json!(out)), ("width".to_owned(), json!(width)), ("height".to_owned(), json!(height))]);
    }
    Ok(answer)
}

/// The picture of a signature at `path`, all in `color` if there is one.
fn signature_image(path: &str, color: Option<[f64; 3]>) -> Result<SignatureImage, Failure> {
    let bad = |e| Failure::new("not-an-image", e);
    let image = SignatureImage::from_bytes(&read(path)?).map_err(bad)?;
    let Some([r, g, b]) = color.map(|c| c.map(|v| (v * 255.0).round() as u8)) else { return Ok(image) };
    let [width, height] = image.size().map(|v| u32::try_from(v).unwrap_or(0));
    SignatureImage::from_rgba(width, height, image.rgba().as_chunks::<4>().0.iter().flat_map(|p| [r, g, b, p[3]]).collect()).map_err(bad)
}

/// `sign FILE --out FILE [--id FILE] [--image FILE]`: with an identity a digital signature, showing
/// the drawing or picture if there is one; without, the drawing or picture alone on the page.
pub fn sign_document(args: impl Iterator<Item = String>) -> Result<Value, Failure> {
    let args = Args::parse(args, &["--out", "--id", "--image"], &[])?;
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
    if wanted.color.is_some_and(|c| !c.iter().all(|v| (0.0..=1.0).contains(v))) {
        return Err(Failure::usage("a colour has three parts from 0 to 1"));
    }
    let picture = match args.get("--image") {
        Some(_) if wanted.strokes.is_some() => return Err(Failure::usage("give a drawing or a picture, not both")),
        Some(path) => Some(signature_image(path, wanted.color)?),
        None => None,
    };
    let drawing = match &wanted.strokes {
        Some(strokes) => Some((strokes, extent(strokes).ok_or_else(|| Failure::usage("the drawing is empty"))?)),
        None => None,
    };

    let (a, b) = (page.view_to_user_f64(shown[0], shown[1]), page.view_to_user_f64(shown[0] + shown[2], shown[1] + shown[3]));
    let rect = [a[0].min(b[0]), a[1].min(b[1]), a[0].max(b[0]), a[1].max(b[1])];

    let signed = if let Some(id) = args.get("--id") {
        let id = open_id(id, wanted.id_password.as_deref().unwrap_or_default())?;
        if !id.certificate.valid_at(sign::Time::from_unix(session.now_secs())) {
            return Err(Failure::new("id-expired", "the certificate is not valid today"));
        }
        if drawing.is_some() && wanted.color.is_some_and(|c| c != [0.0; 3]) {
            return Err(Failure::usage("a drawing in a digital signature is black; send a coloured one as a picture"));
        }
        let options = SignOptions {
            page: wanted.page,
            rect: Some(rect),
            graphic: match drawing {
                Some((strokes, _)) => Some(sign::Graphic::Strokes(strokes.iter().map(|s| s.iter().map(|p| [p[0], -p[1]]).collect()).collect())),
                None => picture.map(|p| p.graphic()),
            },
            ..SignOptions::default()
        };
        session.sign(doc, &id, options)?
    } else if open.is_signed() {
        return Err(Failure::new("already-signed", "adding ink would change what was digitally signed"));
    } else if let Some(picture) = picture {
        // Fitted into the place as the drawing is, upright on a page that is shown turned.
        session.apply(
            doc,
            Edit::AddCustomStamp {
                page: wanted.page,
                rect,
                name: "Signature".into(),
                file: MarkFile { name: "signature.png".into(), bytes: picture.bytes().clone(), page: 0 },
                author: String::new(),
                line: None,
            },
        )?;
        session.save_bytes(doc)?
    } else {
        let (strokes, [x0, y0, x1, y1]) = drawing.ok_or_else(|| Failure::usage("a signature needs a drawing, a picture or a certificate"))?;
        // As large as fits the place, in its middle, with room for the ink's own width.
        let scale = (shown[2] / (x1 - x0 + INK)).min(shown[3] / (y1 - y0 + INK));
        let (dx, dy) = (shown[0] + shown[2] / 2.0 - (x0 + x1) / 2.0 * scale, shown[1] + shown[3] / 2.0 - (y0 + y1) / 2.0 * scale);
        let placed = strokes.iter().map(|s| s.iter().map(|p| page.view_to_user_f64(p[0] * scale + dx, p[1] * scale + dy)).collect()).collect();
        let shape = Shape::Signature { strokes: placed };
        let style = Style { width: (scale * INK).clamp(0.5, 6.0), color: wanted.color.unwrap_or_default(), ..Style::default_for(&shape) };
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
