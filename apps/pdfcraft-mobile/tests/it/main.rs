//! Runs the program the way the Android app does: files in, files and one JSON line out.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use craft_image_codecs::{ChannelLayout, EncodeOptions, Format, Image};
use serde_json::Value;

struct Dir(PathBuf);

impl Dir {
    fn new(name: &str) -> Self {
        let dir = std::env::temp_dir().join(format!("pdfcraft-mobile-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        Self(dir)
    }

    fn path(&self, name: &str) -> String {
        self.0.join(name).to_string_lossy().into_owned()
    }

    fn photo(&self, name: &str, width: u32, height: u32) -> String {
        let pixels = (0..width * height).flat_map(|i| if i % width < width / 2 { [200, 60, 40] } else { [230, 225, 210] }).collect();
        let image = Image::from_u8(width, height, ChannelLayout::Rgb, pixels).unwrap();
        let path = self.path(name);
        std::fs::write(&path, craft_image_codecs::encode(&image, Format::Jpeg, &EncodeOptions::default()).unwrap()).unwrap();
        path
    }
}

impl Drop for Dir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

fn run_with(args: &[&str], input: &str) -> Result<Value, Value> {
    let mut child = Command::new(env!("CARGO_BIN_EXE_pdfcraft-mobile"))
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    // A command that takes no password may exit before it is written.
    let _ = child.stdin.take().unwrap().write_all(input.as_bytes());
    let out = child.wait_with_output().unwrap();
    let json = |bytes: &[u8]| serde_json::from_slice(bytes).unwrap_or_else(|e| panic!("{e}: {}", String::from_utf8_lossy(bytes)));
    if out.status.success() { Ok(json(&out.stdout)) } else { Err(json(&out.stderr)) }
}

fn run(args: &[&str]) -> Result<Value, Value> {
    run_with(args, "")
}

fn image(path: &str) -> Image {
    craft_image_codecs::decode(&std::fs::read(path).unwrap()).unwrap()
}

#[test]
fn a_scan_becomes_a_pdf_whose_pages_follow_the_photos_and_export_as_pictures() {
    let d = Dir::new("scan");
    let (tall, wide, pdf) = (d.photo("tall.jpg", 300, 400), d.photo("wide.jpg", 400, 300), d.path("scan.pdf"));
    let made = run(&["create", "--out", &pdf, "--page", "a4", &tall, &wide]).unwrap();
    assert_eq!(made["pages"], 2);

    let info = run(&["info", &pdf]).unwrap();
    let side = |page: usize, i: usize| info["pages"][page][i].as_f64().unwrap();
    assert!(side(0, 0) < side(0, 1), "a portrait photo gets a portrait sheet");
    assert!(side(1, 0) > side(1, 1), "a landscape photo gets a landscape sheet");
    assert_eq!(info["mayCopy"], true);

    for (format, magic) in [("jpeg", &b"\xFF\xD8"[..]), ("png", &b"\x89PNG"[..])] {
        let out = run(&["render", &pdf, "--out", &d.path("page-"), "--width", "200", "--format", format, "--export"]).unwrap();
        let files = out["files"].as_array().unwrap();
        assert_eq!(files.len(), 2);
        let first = files[0]["path"].as_str().unwrap();
        assert!(std::fs::read(first).unwrap().starts_with(magic));
        let drawn = image(first);
        assert!(drawn.width().abs_diff(200) <= 1 && drawn.height() > drawn.width());
        let centre = |x: u32| &drawn.data()[((drawn.height() / 2 * drawn.width() + x) * 3) as usize..][..3];
        assert!(centre(50)[0] > centre(50)[2] + 100, "the photo's red half is on the left: {:?}", centre(50));
    }
}

#[test]
fn a_filter_keeps_the_picture_size_and_a_turn_swaps_its_sides() {
    let d = Dir::new("filter");
    let photo = d.photo("in.jpg", 300, 400);
    let (vivid, bw) = (d.path("vivid.jpg"), d.path("bw.png"));
    run(&["filter", &photo, "--out", &vivid, "--filter", "vivid"]).unwrap();
    assert_eq!(image(&vivid).dimensions(), (300, 400));
    run(&["filter", &photo, "--out", &bw, "--filter", "bw", "--turn", "1"]).unwrap();
    let bw_image = image(&bw);
    assert_eq!(bw_image.dimensions(), (400, 300));
    assert!(bw_image.to_rgba8().as_chunks::<4>().0.iter().all(|p| p[..3] == [0; 3] || p[..3] == [255; 3]));
    // Both kinds of output go into one document.
    assert_eq!(run(&["create", "--out", &d.path("both.pdf"), &vivid, &bw]).unwrap()["pages"], 2);
}

#[test]
fn failures_name_their_kind_and_write_nothing() {
    let d = Dir::new("failures");
    let (junk, out) = (d.path("junk"), d.path("out.pdf"));
    std::fs::write(&junk, b"not a document").unwrap();
    let code = |r: Result<Value, Value>| r.unwrap_err()["error"].as_str().unwrap().to_owned();
    assert_eq!(code(run(&["info", &junk])), "not-a-pdf");
    assert_eq!(code(run(&["info", &d.path("missing.pdf")])), "read");
    assert_eq!(code(run(&["create", "--out", &out, &junk])), "not-an-image");
    assert_eq!(code(run(&["filter", &junk, "--out", &out, "--filter", "vivid"])), "not-an-image");
    let photo = d.photo("p.jpg", 60, 80);
    assert_eq!(code(run(&["filter", &photo, "--out", &out, "--filter", "sepia"])), "usage");
    assert!(!Path::new(&out).exists());
    run(&["create", "--out", &out, &photo]).unwrap();
    assert_eq!(code(run(&["render", &out, "--out", &d.path("x"), "--width", "100", "--pages", "0-5"])), "usage");
}

/// A protected file asks for its password, tells a wrong one apart, and honours a no-copying
/// restriction when pages are exported but not when they are only shown.
#[test]
fn a_protected_document_needs_its_password_and_keeps_its_restrictions() {
    let d = Dir::new("password");
    let (plain, locked) = (d.path("plain.pdf"), d.path("locked.pdf"));
    run(&["create", "--out", &plain, &d.photo("p.jpg", 60, 80)]).unwrap();
    let mut doc = pdfcraft_cos::Document::open(std::sync::Arc::new(std::fs::read(&plain).unwrap())).unwrap();
    protect(&mut doc);
    std::fs::write(&locked, pdfcraft_cos::write_full(&doc, &pdfcraft_cos::SaveOptions::default()).unwrap()).unwrap();

    assert_eq!(run(&["info", &locked]).unwrap_err()["error"], "needs-password");
    assert_eq!(run_with(&["info", &locked, "--password-stdin"], "wrong").unwrap_err()["error"], "wrong-password");
    assert_eq!(run_with(&["info", &locked, "--password-stdin"], "reader\n").unwrap()["mayCopy"], false);
    let shown = d.path("shown-");
    let render = ["render", &locked, "--out", &shown, "--width", "100", "--password-stdin"];
    assert!(run_with(&render, "reader").is_ok());
    let export = [&render[..], &["--export"]].concat();
    assert_eq!(run_with(&export, "reader").unwrap_err()["error"], "not-permitted");
    assert!(run_with(&export, "owner").is_ok());
}

fn protect(doc: &mut pdfcraft_cos::Document) {
    doc.set_encryption(&pdfcraft_cos::NewEncryption {
        algorithm: pdfcraft_cos::Algorithm::Aes256,
        user_password: "reader",
        owner_password: "owner",
        permissions: !(1 << 4), // everything but bit 5, copying
        encrypt_metadata: true,
        seed: [7; 32],
    })
    .unwrap();
}

/// How dark the page is inside `[left, top, right, bottom]` (parts of the page).
fn ink(d: &Dir, pdf: &str, page: usize, place: [f64; 4]) -> usize {
    let drawn = run(&["render", pdf, "--out", &d.path("ink-"), "--width", "400", "--format", "png", "--pages", &page.to_string()]).unwrap();
    let picture = image(drawn["files"][0]["path"].as_str().unwrap()).to_rgba8();
    let (w, h) = (drawn["files"][0]["width"].as_u64().unwrap() as f64, drawn["files"][0]["height"].as_u64().unwrap() as f64);
    let inside = |i: usize| {
        let (x, y) = ((i as f64 % w) / w, (i as f64 / w).floor() / h);
        x >= place[0] && y >= place[1] && x <= place[2] && y <= place[3]
    };
    picture.as_chunks::<4>().0.iter().enumerate().filter(|(i, p)| inside(*i) && p[0] < 100 && p[1] < 100 && p[2] < 100).count()
}

const STROKES: &str = "[[[0.1,0.3],[0.3,0.1],[0.5,0.3],[0.9,0.1]],[[0.2,0.2],[0.8,0.2]]]";

/// A drawing lands where it was put, also on a page shown turned, and only there.
#[test]
fn a_drawn_signature_lands_where_it_was_placed() {
    let d = Dir::new("draw");
    let (plain, turned, out) = (d.path("plain.pdf"), d.path("turned.pdf"), d.path("out.pdf"));
    let blank = d.path("blank.png");
    let white = Image::from_u8(60, 80, ChannelLayout::Rgb, vec![255; 60 * 80 * 3]).unwrap();
    std::fs::write(&blank, craft_image_codecs::encode(&white, Format::Png, &EncodeOptions::default()).unwrap()).unwrap();
    run(&["create", "--out", &plain, &blank, &blank]).unwrap();
    let mut doc = pdfcraft_cos::Document::open(std::sync::Arc::new(std::fs::read(&plain).unwrap())).unwrap();
    let pages: Vec<_> = doc.scan_objects().filter(|(_, o)| o.as_dict().is_some_and(|d| d.name(b"Type") == Some(b"Page"))).map(|(r, _)| r).collect();
    for page in pages {
        doc.update_dict(page, |p| p.set(b"Rotate".to_vec(), pdfcraft_cos::Object::Int(90))).unwrap();
    }
    std::fs::write(&turned, pdfcraft_cos::write_full(&doc, &pdfcraft_cos::SaveOptions::default()).unwrap()).unwrap();

    for pdf in [&plain, &turned] {
        run_with(&["sign", pdf, "--out", &out], &format!(r#"{{"page":1,"place":[0.5,0.7,0.4,0.1],"strokes":{STROKES}}}"#)).unwrap();
        let there = ink(&d, &out, 1, [0.49, 0.69, 0.91, 0.81]);
        assert!(there > 20, "{pdf}: only {there} dark pixels");
        assert_eq!(ink(&d, &out, 1, [0.0, 0.0, 1.0, 1.0]), there, "{pdf}: ink outside its place");
        assert_eq!(ink(&d, &out, 0, [0.0, 0.0, 1.0, 1.0]), 0, "{pdf}: ink on the other page");
        assert_eq!(run(&["info", &out]).unwrap()["signatures"].as_array().unwrap().len(), 0, "ink is no digital signature");
    }
}

#[test]
fn a_certificate_made_here_signs_and_later_changes_show() {
    let d = Dir::new("certificate");
    let (pdf, one, two, id) = (d.path("in.pdf"), d.path("one.pdf"), d.path("two.pdf"), d.path("me.p12"));
    run(&["create", "--out", &pdf, &d.photo("p.jpg", 300, 400)]).unwrap();
    let code = |r: Result<Value, Value>| r.unwrap_err()["error"].as_str().unwrap().to_owned();
    assert_eq!(code(run_with(&["new-id", "--out", &id], r#"{"name":"Asha Rao","idPassword":"short"}"#)), "short-password");
    let made = run_with(&["new-id", "--out", &id], r#"{"name":"Asha Rao","idPassword":"long enough"}"#).unwrap();
    assert_eq!(made["name"], "Asha Rao");
    assert_eq!(run_with(&["show-id", &id], r#"{"idPassword":"long enough"}"#).unwrap(), made);
    assert_eq!(code(run_with(&["show-id", &id], r#"{"idPassword":"something else"}"#)), "wrong-id-password");
    assert_eq!(code(run_with(&["show-id", &pdf], r#"{"idPassword":"long enough"}"#)), "not-an-id");

    let request = |password: &str| format!(r#"{{"page":0,"place":[0.1,0.8,0.5,0.1],"strokes":{STROKES},"idPassword":"{password}"}}"#);
    assert_eq!(code(run_with(&["sign", &pdf, "--out", &one, "--id", &id], &request("something else"))), "wrong-id-password");
    assert!(!Path::new(&one).exists());
    run_with(&["sign", &pdf, "--out", &one, "--id", &id], &request("long enough")).unwrap();
    assert!(ink(&d, &one, 0, [0.1, 0.8, 0.6, 0.9]) > 20, "the signature shows on the page");
    let signatures = |path: &str| run(&["info", path]).unwrap()["signatures"].clone();
    assert_eq!(signatures(&one), serde_json::json!([{ "signer": "Asha Rao", "intact": true }]));

    // Ink would break it; a second signature doesn't.
    assert_eq!(code(run_with(&["sign", &one, "--out", &two], &request(""))), "already-signed");
    run_with(&["sign", &one, "--out", &two, "--id", &id], &request("long enough")).unwrap();
    assert!(signatures(&two).as_array().is_some_and(|s| s.len() == 2 && s.iter().all(|s| s["intact"] == true)));

    let mut bytes = std::fs::read(&one).unwrap();
    let at = bytes.windows(8).position(|w| w == b"PdfCraft").unwrap();
    bytes[at] = b'X';
    std::fs::write(&one, bytes).unwrap();
    assert_eq!(signatures(&one)[0]["intact"], false);
}
