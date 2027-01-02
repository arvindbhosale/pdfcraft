//! Runs the program the way the Android app does: files in, files and one JSON line out.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use craft_image_codecs::{ChannelLayout, EncodeOptions, Format, Image};
use serde_json::{Value, json};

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
fn a_filter_keeps_the_picture_shape_and_a_turn_swaps_its_sides() {
    let d = Dir::new("filter");
    let photo = d.photo("in.jpg", 300, 400);
    let (vivid, bw) = (d.path("vivid.jpg"), d.path("bw.png"));
    run(&["filter", &photo, "--out", &vivid, "--filter", "vivid"]).unwrap();
    assert_eq!(image(&vivid).dimensions(), (300, 400));
    run(&["filter", &photo, "--out", &bw, "--filter", "bw", "--turn", "1", "--preview"]).unwrap();
    assert_eq!(image(&bw).dimensions(), (400, 300));
    // Kept, it is larger: letters in two tones need the pixels.
    run(&["filter", &photo, "--out", &bw, "--filter", "bw", "--turn", "1"]).unwrap();
    let bw_image = image(&bw);
    assert!(bw_image.width() > 400 && bw_image.width() * 3 == bw_image.height() * 4);
    assert!(bw_image.to_rgba8().as_chunks::<4>().0.iter().all(|p| p[..3] == [0; 3] || p[..3] == [255; 3]));
    // Both kinds of output go into one document.
    assert_eq!(run(&["create", "--out", &d.path("both.pdf"), &vivid, &bw]).unwrap()["pages"], 2);
}

#[test]
fn a_poster_is_exported_as_finely_as_it_fits() {
    let d = Dir::new("poster");
    let (photo, pdf) = (d.photo("in.jpg", 300, 400), d.path("poster.pdf"));
    // A page 300 dpi would make about 9900 pixels high, as the desktop app makes from a large photo.
    let images = [("in.jpg".to_owned(), std::fs::read(&photo).unwrap())];
    let doc = pdfcraft_create::from_images_with(
        &images,
        pdfcraft_create::ImageResolution::Embedded,
        pdfcraft_create::ImagePage::fixed((1684.0, 2384.0), true),
    )
    .unwrap();
    std::fs::write(&pdf, pdfcraft_cos::write_full(&doc, &pdfcraft_cos::SaveOptions::default()).unwrap()).unwrap();
    let out = run(&["render", &pdf, "--out", &d.path("page-"), "--dpi", "300", "--export"]).unwrap();
    assert!(out["files"][0]["height"].as_u64().unwrap() * 72 >= 2384 * 200, "finer than the 200 dpi floor: {out}");
}

#[test]
fn failures_name_their_kind_and_write_nothing() {
    let d = Dir::new("failures");
    let (junk, out) = (d.path("junk"), d.path("out.pdf"));
    std::fs::write(&junk, b"not a document").unwrap();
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

/// Two blank pages, and the same ones shown turned.
fn blank_pages(d: &Dir) -> [String; 2] {
    let (plain, turned) = (d.path("plain.pdf"), d.path("turned.pdf"));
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
    [plain, turned]
}

/// A drawing lands where it was put, also on a page shown turned, and only there.
#[test]
fn a_drawn_signature_lands_where_it_was_placed() {
    let d = Dir::new("draw");
    let out = d.path("out.pdf");
    for pdf in &blank_pages(&d) {
        run_with(&["sign", pdf, "--out", &out], &format!(r#"{{"page":1,"place":[0.5,0.7,0.4,0.1],"strokes":{STROKES}}}"#)).unwrap();
        let there = ink(&d, &out, 1, [0.49, 0.69, 0.91, 0.81]);
        assert!(there > 20, "{pdf}: only {there} dark pixels");
        assert_eq!(ink(&d, &out, 1, [0.0, 0.0, 1.0, 1.0]), there, "{pdf}: ink outside its place");
        assert_eq!(ink(&d, &out, 0, [0.0, 0.0, 1.0, 1.0]), 0, "{pdf}: ink on the other page");
        assert_eq!(run(&["info", &out]).unwrap()["signatures"].as_array().unwrap().len(), 0, "ink is no digital signature");
    }
}

/// A signature on paper: a slanted blue line with a thick left end, in light that falls off to one side.
/// With `clear` there is no paper, as in a picture cut out before.
fn signed_paper(d: &Dir, name: &str, clear: bool) -> String {
    let (w, h) = (600u32, 800u32);
    let pixel = |i: u32| {
        let (x, y) = (i % w, i / w);
        let line = (150..450).contains(&x) && (y + x / 5).abs_diff(480) < if x < 200 { 12 } else { 4 };
        let paper = (230 - x / 8) as u8;
        match (line, clear) {
            (true, _) => [30, 40, 130, 255],
            (false, true) => [0; 4],
            (false, false) => [paper, paper, paper - 15, 255],
        }
    };
    let picture = Image::from_u8(w, h, ChannelLayout::Rgba, (0..w * h).flat_map(pixel).collect()).unwrap();
    let path = d.path(name);
    std::fs::write(&path, craft_image_codecs::encode(&picture, Format::Png, &EncodeOptions::default()).unwrap()).unwrap();
    path
}

/// The paper goes and the ink stays, in its own colour; the person can frame, turn or keep the picture.
#[test]
fn a_signature_is_taken_from_a_photo() {
    let d = Dir::new("photo");
    let out = d.path("signature.png");
    for clear in [false, true] {
        let photo = signed_paper(&d, "photo.png", clear);
        let found = run_with(&["signature", &photo, "--out", &out], "{}").unwrap();
        let picture = image(&out).to_rgba8();
        let (width, height) = (found["width"].as_u64().unwrap() as usize, found["height"].as_u64().unwrap() as usize);
        assert!(width > 250 && width < 400 && height < 200, "trimmed to the ink: {found}");
        let pixels = picture.as_chunks::<4>().0;
        assert_eq!(pixels[0][3], 0, "the paper is clear");
        let solid: Vec<_> = pixels.iter().filter(|p| p[3] > 200).collect();
        assert!(solid.len() > 1000 && solid.iter().all(|p| p[2] > p[0] + 50), "blue ink, {} pixels", solid.len());

        // Turned by hand, the same signature stands up.
        let turned = run_with(&["signature", &photo, "--out", &out], r#"{"turn":1,"frame":[0,0,1,1]}"#).unwrap();
        assert!(turned["height"].as_u64() > turned["width"].as_u64(), "{turned}");

        let kept = run_with(&["signature", &photo, "--out", &out], r#"{"keep":true,"frame":[0,0,0.5,0.5]}"#).unwrap();
        assert_eq!((kept["width"].as_u64(), kept["height"].as_u64()), (Some(300), Some(400)));
        assert_eq!(image(&out).to_rgba8()[3], if clear { 0 } else { 255 });
    }
    let nothing = d.path("nothing.png");
    let none = run_with(&["signature", &signed_paper(&d, "photo.png", false), "--out", &nothing], r#"{"frame":[0,0,1,0.2]}"#).unwrap();
    assert!(none["path"].is_null() && none["frame"].is_array() && !Path::new(&nothing).exists());
}

/// A picture of a signature goes where a drawing would, the right way up, and into a digital signature.
#[test]
fn a_photographed_signature_lands_where_it_was_placed() {
    let d = Dir::new("picture");
    let (out, mark, id) = (d.path("out.pdf"), d.path("signature.png"), d.path("me.p12"));
    run_with(&["signature", &signed_paper(&d, "photo.png", false), "--out", &mark], "{}").unwrap();
    for pdf in &blank_pages(&d) {
        let request = r#"{"page":1,"place":[0.2,0.6,0.6,0.2],"color":[0,0,0]}"#;
        run_with(&["sign", pdf, "--out", &out, "--image", &mark], request).unwrap();
        let there = ink(&d, &out, 1, [0.19, 0.59, 0.81, 0.81]);
        assert!(there > 100, "{pdf}: only {there} dark pixels");
        assert_eq!(ink(&d, &out, 1, [0.0, 0.0, 1.0, 1.0]), there, "{pdf}: ink outside its place");
        assert_eq!(ink(&d, &out, 0, [0.0, 0.0, 1.0, 1.0]), 0, "{pdf}: ink on the other page");
        // Its thick end is on the left, and that end is the lower one.
        let (left, right) = (ink(&d, &out, 1, [0.19, 0.7, 0.5, 0.81]), ink(&d, &out, 1, [0.5, 0.7, 0.81, 0.81]));
        assert!(left > right * 2, "{pdf}: {left} dark pixels at the lower left, {right} at the lower right");
    }
    run_with(&["new-id", "--out", &id], r#"{"name":"Asha Rao","idPassword":"long enough"}"#).unwrap();
    let request = r#"{"page":0,"place":[0.2,0.6,0.6,0.2],"color":[0,0,0],"idPassword":"long enough"}"#;
    run_with(&["sign", &d.path("plain.pdf"), "--out", &out, "--image", &mark, "--id", &id], request).unwrap();
    assert!(ink(&d, &out, 0, [0.2, 0.6, 0.5, 0.8]) > 50, "the picture is in the digital signature");
    assert_eq!(run(&["info", &out]).unwrap()["signatures"][0]["intact"], true);
}

#[test]
fn a_drawn_signature_takes_a_colour() {
    let d = Dir::new("colour");
    let ([plain, _], out) = (blank_pages(&d), d.path("out.pdf"));
    run_with(&["sign", &plain, "--out", &out], r#"{"page":0,"place":[0.1,0.4,0.8,0.2],"strokes":[[[0.1,0.1],[0.9,0.1]]],"color":[0.1,0.3,0.8]}"#)
        .unwrap();
    let [r, _, b] = colour_at(&d, &out, 0.5, 0.5);
    assert!(b > r + 100, "blue ink, not {r} {b}");
}

#[test]
fn a_certificate_made_here_signs_and_later_changes_show() {
    let d = Dir::new("certificate");
    let (pdf, one, two, id) = (d.path("in.pdf"), d.path("one.pdf"), d.path("two.pdf"), d.path("me.p12"));
    run(&["create", "--out", &pdf, &d.photo("p.jpg", 300, 400)]).unwrap();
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

/// Pages of one colour each, so their order shows: page `i` is `i * 40` grey, wider than tall when odd.
fn numbered(d: &Dir, name: &str, count: u8) -> String {
    let pictures: Vec<String> = (0..count)
        .map(|i| {
            let (w, h) = if i % 2 == 1 { (80, 60) } else { (60, 80) };
            let page = Image::from_u8(w, h, ChannelLayout::Rgb, vec![i * 40; 60 * 80 * 3]).unwrap();
            let path = d.path(&format!("{name}-{i}.png"));
            std::fs::write(&path, craft_image_codecs::encode(&page, Format::Png, &EncodeOptions::default()).unwrap()).unwrap();
            path
        })
        .collect();
    let out = d.path(name);
    let mut args = vec!["create", "--out", &out, "--page", "fit"];
    args.extend(pictures.iter().map(String::as_str));
    run(&args).unwrap();
    out
}

/// Which numbered page each page is, read off its colour.
fn order(d: &Dir, pdf: &str, password: &str) -> Vec<u8> {
    let drawn = run_with(&["render", pdf, "--out", &d.path("order-"), "--width", "40", "--format", "png", "--password-stdin"], password).unwrap();
    let files = drawn["files"].as_array().unwrap();
    files
        .iter()
        .map(|f| {
            let picture = image(f["path"].as_str().unwrap());
            (picture.data()[picture.data().len() / 2] + 20) / 40
        })
        .collect()
}

fn code(r: Result<Value, Value>) -> String {
    r.unwrap_err()["error"].as_str().unwrap().to_owned()
}

#[test]
fn documents_are_merged_split_and_rearranged() {
    let d = Dir::new("tools");
    let (four, two, out) = (numbered(&d, "four.pdf", 4), numbered(&d, "two.pdf", 2), d.path("out.pdf"));

    let merge = ["merge", "--out", &out, &two, &four];
    assert_eq!(run_with(&merge, r#"{"names":["Two","Four"]}"#).unwrap()["pages"], 6);
    assert_eq!(order(&d, &out, ""), [0, 1, 0, 1, 2, 3]);

    let parts = run_with(&["split", &four, "--out", &d.path("part-")], r#"{"parts":[[0,2],[3,3]]}"#).unwrap();
    let found: Vec<_> = parts["files"].as_array().unwrap().iter().map(|f| order(&d, f["path"].as_str().unwrap(), "")).collect();
    assert_eq!(found, [vec![0, 1, 2], vec![3]]);

    run_with(&["pages", &four, "--out", &out], r#"{"pages":[[3,0],[0,1],[2,0]]}"#).unwrap();
    assert_eq!(order(&d, &out, ""), [3, 0, 2]);
    let shown = run(&["info", &out]).unwrap();
    assert!(shown["pages"][1][0].as_f64() > shown["pages"][1][1].as_f64(), "the turned page lies on its side");
    assert!(shown["pages"][2][0].as_f64() < shown["pages"][2][1].as_f64(), "the others don't");

    for bad in [r#"{"pages":[]}"#, r#"{"pages":[[4,0]]}"#, r#"{"pages":[[1,0],[1,0]]}"#, r#"{"pages":[[1,4]]}"#] {
        assert_eq!(code(run_with(&["pages", &four, "--out", &out], bad)), "usage", "{bad}");
    }
    assert_eq!(code(run_with(&["split", &four, "--out", &out], r#"{"parts":[[2,4]]}"#)), "usage");
}

/// What a person removes before sharing must not still be in the file.
#[test]
fn a_removed_page_leaves_the_file() {
    let d = Dir::new("removed");
    let (photo, blank, pdf, out) = (d.photo("p.jpg", 900, 1200), d.photo("small.jpg", 20, 30), d.path("in.pdf"), d.path("out.pdf"));
    run(&["create", "--out", &pdf, &blank, &photo]).unwrap();
    run_with(&["pages", &pdf, "--out", &out], r#"{"pages":[[0,0]]}"#).unwrap();
    let kept = std::fs::read(&out).unwrap();
    let picture = std::fs::read(&photo).unwrap();
    let mark = &picture[picture.len() / 2..][..64];
    let holds = |bytes: &[u8]| bytes.windows(mark.len()).any(|w| w == mark);
    assert!(holds(&std::fs::read(&pdf).unwrap()), "the picture is stored as it came");
    assert!(!holds(&kept));
}

#[test]
fn a_password_is_added_kept_and_removed() {
    let d = Dir::new("protect");
    let (plain, locked, turned, open) = (numbered(&d, "plain.pdf", 3), d.path("locked.pdf"), d.path("turned.pdf"), d.path("open.pdf"));
    run_with(&["protect", &plain, "--out", &locked], r#"{"newPassword":"पासवर्ड 1"}"#).unwrap();
    assert_eq!(code(run(&["info", &locked])), "needs-password");
    assert_eq!(run_with(&["info", &locked, "--password-stdin"], "पासवर्ड 1").unwrap()["mayCopy"], true);

    let merge = ["merge", "--out", &open, &plain, &locked];
    let refused = run_with(&merge, r#"{"names":["Plain","Locked"]}"#).unwrap_err();
    assert_eq!((refused["error"].as_str(), refused["message"].as_str()), (Some("merge-protected"), Some("Locked")));

    run_with(&["pages", &locked, "--out", &turned], r#"{"password":"पासवर्ड 1","pages":[[2,0],[0,0]]}"#).unwrap();
    assert_eq!(code(run(&["info", &turned])), "needs-password");
    assert_eq!(order(&d, &turned, "पासवर्ड 1"), [2, 0]);

    assert_eq!(code(run_with(&["unprotect", &locked, "--out", &open], r#"{"password":"wrong"}"#)), "wrong-password");
    run_with(&["unprotect", &locked, "--out", &open], r#"{"password":"पासवर्ड 1"}"#).unwrap();
    assert_eq!(order(&d, &open, ""), [0, 1, 2]);
}

#[test]
fn a_large_scan_is_compressed_and_a_small_one_is_left_alone() {
    let d = Dir::new("compress");
    let (pdf, out, again) = (d.path("in.pdf"), d.path("out.pdf"), d.path("again.pdf"));
    // Fine detail at 600 dpi: far more than a screen or a printer needs.
    let noise = (0..2400u32 * 3200).flat_map(|i| [(i.wrapping_mul(2_654_435_761) >> 25) as u8 + 100; 3]).collect();
    let photo = d.path("noise.jpg");
    let picture = Image::from_u8(2400, 3200, ChannelLayout::Rgb, noise).unwrap();
    std::fs::write(&photo, craft_image_codecs::encode(&picture, Format::Jpeg, &EncodeOptions::default()).unwrap()).unwrap();
    run(&["create", "--out", &pdf, &photo]).unwrap();
    let before = std::fs::metadata(&pdf).unwrap().len();
    let made = run_with(&["compress", &pdf, "--out", &out, "--quality", "screen"], "{}").unwrap();
    assert!(made["size"].as_u64().unwrap() < before / 2, "{made} from {before}");
    assert_eq!(code(run_with(&["compress", &out, "--out", &again, "--quality", "print"], "{}")), "not-smaller");
    assert!(!Path::new(&again).exists());
}

/// A page of text as an office program would write it, shown turned by `rotate`.
fn letter(d: &Dir, name: &str, rotate: u32) -> String {
    let content = "BT /F1 18 Tf 50 520 Td (Total due: 1200) Tj ET BT /F1 12 Tf 50 400 Td (Second paragraph) Tj ET";
    let objects = [
        "<</Type/Catalog/Pages 2 0 R>>".to_owned(),
        "<</Type/Pages/Kids[3 0 R]/Count 1>>".to_owned(),
        format!("<</Type/Page/Parent 2 0 R/Rotate {rotate}/MediaBox[0 0 400 600]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>"),
        format!("<</Length {}>>stream\n{content}\nendstream", content.len()),
        "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>".to_owned(),
    ];
    let (mut pdf, mut table) = ("%PDF-1.7\n".to_owned(), "0000000000 65535 f \n".to_owned());
    for (i, object) in objects.iter().enumerate() {
        table += &format!("{:010} 00000 n \n", pdf.len());
        pdf += &format!("{} 0 obj\n{object}\nendobj\n", i + 1);
    }
    let start = pdf.len();
    pdf += &format!("xref\n0 6\n{table}trailer<</Size 6/Root 1 0 R>>\nstartxref\n{start}\n%%EOF");
    let path = d.path(name);
    std::fs::write(&path, pdf).unwrap();
    path
}

fn paragraphs(pdf: &str, request: &str) -> Vec<Value> {
    run_with(&["text", pdf, "--page", "0"], request).unwrap()["paragraphs"].as_array().unwrap().clone()
}

fn texts(pdf: &str) -> Vec<String> {
    paragraphs(pdf, "{}").iter().map(|p| p["text"].as_str().unwrap().to_owned()).collect()
}

fn edit(pdf: &str, out: &str, changes: Value) -> Result<Value, Value> {
    run_with(&["edit", pdf, "--out", out], &json!({ "changes": changes }).to_string())
}

/// The colour at a place on the first page, given in parts of its width and height.
fn colour_at(d: &Dir, pdf: &str, x: f64, y: f64) -> [u8; 3] {
    let drawn = run(&["render", pdf, "--out", &d.path("look-"), "--width", "400", "--format", "png"]).unwrap();
    let picture = image(drawn["files"][0]["path"].as_str().unwrap());
    let (w, h) = (f64::from(picture.width()), f64::from(picture.height()));
    let at = ((y * h) as usize * picture.width() as usize + (x * w) as usize) * 3;
    let data = picture.converted(ChannelLayout::Rgb, craft_image_codecs::SampleType::U8).into_owned().into_data();
    [data[at], data[at + 1], data[at + 2]]
}

#[test]
fn a_page_is_edited_where_it_is_shown_and_the_rest_stays() {
    let d = Dir::new("edit");
    for (rotate, name) in [(0, "plain.pdf"), (90, "turned.pdf")] {
        let (pdf, out) = (letter(&d, name, rotate), d.path("edited.pdf"));
        let found = paragraphs(&pdf, "{}");
        let side = |i: usize| found[0]["rect"][i].as_f64().unwrap();
        assert_eq!(rotate == 0, side(2) - side(0) > side(3) - side(1), "the text's box is where the page shows it");
        edit(
            &pdf,
            &out,
            json!([
                { "page": 0, "type": "retype", "block": 0, "was": "Total due: 1200", "text": "Total due: ₹950" },
                { "page": 0, "type": "write", "at": [0.1, 0.5], "text": "Written later", "size": 14, "color": [0, 0, 1], "bold": true },
                { "page": 0, "type": "draw", "strokes": [[[0.1, 0.8], [0.5, 0.8]]], "width": 12, "color": [1, 0, 0], "highlight": false },
                { "page": 0, "type": "draw", "strokes": [[[0.1, 0.9], [0.5, 0.9]]], "width": 12, "color": [1, 1, 0], "highlight": true },
            ]),
        )
        .unwrap();
        assert_eq!(texts(&out), ["Total due: ₹950", "Second paragraph", "Written later"]);
        let written = &paragraphs(&out, "{}")[2]["rect"];
        assert!((written[0].as_f64().unwrap() - 0.1).abs() < 0.02 && (written[1].as_f64().unwrap() - 0.5).abs() < 0.05, "{written}");
        assert_eq!(colour_at(&d, &out, 0.3, 0.8), [255, 0, 0]);
        let [r, _, b] = colour_at(&d, &out, 0.3, 0.9);
        assert!(r > b, "the highlighter colours the page");
    }
    // The list the app chose from is out of date: nothing else is changed in its place.
    let (pdf, out) = (letter(&d, "again.pdf", 0), d.path("none.pdf"));
    let stale = json!([{ "page": 0, "type": "retype", "block": 1, "was": "Total due: 1200", "text": "x" }]);
    assert_eq!(edit(&pdf, &out, stale).unwrap_err()["error"], "tool");
    let unknown = json!([{ "page": 0, "type": "retype", "block": 0, "was": "Total due: 1200", "text": "\u{10FFFD}" }]);
    assert_eq!(edit(&pdf, &out, unknown).unwrap_err()["error"], "no-letter");
    assert!(!Path::new(&out).exists());
}

#[test]
fn what_is_erased_is_gone_from_text_and_from_a_scan() {
    let d = Dir::new("erase");
    let (pdf, out) = (letter(&d, "letter.pdf", 0), d.path("erased.pdf"));
    edit(&pdf, &out, json!([{ "page": 0, "type": "erase", "rect": [0.1, 0.1, 0.9, 0.2], "color": [1, 1, 1] }])).unwrap();
    assert_eq!(texts(&out), ["Second paragraph"]);

    let (scan, photo) = (d.path("scan.pdf"), d.photo("photo.jpg", 600, 800));
    run(&["create", "--out", &scan, "--page", "fit", &photo]).unwrap();
    assert!(texts(&scan).is_empty());
    let before = colour_at(&d, &scan, 0.25, 0.25);
    edit(&scan, &out, json!([{ "page": 0, "type": "erase", "rect": [0.1, 0.1, 0.4, 0.4], "color": [0, 0, 1] }])).unwrap();
    assert_eq!(colour_at(&d, &out, 0.25, 0.25), [0, 0, 255]);
    let after = colour_at(&d, &out, 0.25, 0.7);
    assert!(before.iter().zip(after).all(|(a, b)| a.abs_diff(b) < 12), "the rest of the scan stays: {before:?} {after:?}");
    // The erased pixels at the area's edge don't show as a dark line.
    let white = json!([{ "page": 0, "type": "erase", "rect": [0.1003, 0.1003, 0.4007, 0.4007], "color": [1, 1, 1] }]);
    edit(&scan, &out, white).unwrap();
    let dark =
        (0..60).map(|i| colour_at(&d, &out, 0.37 + f64::from(i) / 1000.0, 0.25)).map(|c| c.iter().map(|v| u32::from(*v)).sum::<u32>()).min().unwrap();
    assert!(dark + 30 > before.iter().map(|v| u32::from(*v)).sum(), "{dark} {before:?}");
}

#[test]
fn a_picture_that_can_only_go_whole_is_left_alone() {
    let d = Dir::new("whole");
    let (scan, photo, out) = (d.path("scan.pdf"), d.photo("photo.jpg", 600, 800), d.path("out.pdf"));
    run(&["create", "--out", &scan, "--page", "fit", &photo]).unwrap();
    // Colours of a kind the engine can't clear pixels in.
    let mut bytes = std::fs::read(&scan).unwrap();
    let at = bytes.windows(10).position(|w| w == b"/DeviceRGB").unwrap();
    bytes[at..at + 10].copy_from_slice(b"/OtherRGBx");
    std::fs::write(&scan, bytes).unwrap();
    let erase = |rect: [f64; 4]| edit(&scan, &out, json!([{ "page": 0, "type": "erase", "rect": rect, "color": [1, 1, 1] }]));
    assert_eq!(erase([0.1, 0.1, 0.4, 0.4]).unwrap_err()["error"], "whole-picture");
    erase([0.0, 0.0, 1.0, 1.0]).unwrap();
}

#[test]
fn an_edited_copy_keeps_its_password() {
    let d = Dir::new("edit-locked");
    let (pdf, locked, out) = (letter(&d, "letter.pdf", 0), d.path("locked.pdf"), d.path("out.pdf"));
    run_with(&["protect", &pdf, "--out", &locked], r#"{"newPassword":"secret"}"#).unwrap();
    let request = json!({ "password": "secret", "changes": [{ "page": 0, "type": "retype", "block": 1, "was": "Second paragraph", "text": "" }] });
    run_with(&["edit", &locked, "--out", &out], &request.to_string()).unwrap();
    assert_eq!(run(&["info", &out]).unwrap_err()["error"], "needs-password");
    assert_eq!(paragraphs(&out, r#"{"password":"secret"}"#).len(), 1, "a paragraph with no text left is removed");
}
