# PDF Craft for Android

A native app (Kotlin, Jetpack Compose) over PdfCraft's Rust PDF code: scan pages with the camera, clean them up,
save them as a PDF, import PDFs and pictures, file them in folders with tags, sign them, share as PDF, JPEG or PNG, and
back up to Google Drive. PDF tools edit pages (change or add text, draw, highlight,
erase), merge, split, arrange pages, compress, and add or remove a password. QR codes can be
read and made.

It is not the desktop interface: that is built for a mouse and keyboard. Its page editing covers text,
drawing, highlighting and erasing, not moving or replacing pictures.

## How it fits together

- `apps/pdfcraft-mobile` is the PDF core: drawing pages, making a PDF from pictures, scan filters. It is a small
  program inside the APK (`libpdfcraft_mobile.so`), which `core/PdfCore.kt` starts once per request. There is no JNI,
  because the workspace forbids `unsafe`, and a PDF that crashes the core doesn't take the app with it.
- Scanning uses Google's ML Kit document scanner (edge detection, cropping, its own touch-up). Phones without it get
  the camera app or the gallery instead.
- Signing is the desktop engine's (`apps/pdfcraft-mobile/src/signing.rs`): a signature that is drawn, typed or taken from a
  photo (`signature` cuts it out of the paper) goes on the page as ink, and can be kept for later; a
  digital one is made with a certificate the person creates in the app or brings as a .p12 file. The certificate file
  stays in the app's private storage, locked with its password, which is asked for each time and never stored. A
  signed copy is a new document. Certificates on USB tokens or smart cards don't work.
- Editing (`apps/pdfcraft-mobile/src/edit.rs`) uses the desktop engine as well. The app keeps a list of changes and a few
  copies along the way; each change is made on top of a copy, and undo returns to one. Erasing is a redaction: what was there leaves the file.
  Only Latin, Greek and Cyrillic letters can be written: the app carries no other fonts.
- The PDF tools are the desktop engine's too (`apps/pdfcraft-mobile/src/tools.rs`). Each makes a new document and leaves
  the original alone.
- `data/Library.kt` keeps each PDF beside a small JSON record with its name, folder, tags and favourite mark. The trash
  is emptied after 30 days.
- QR codes are read by Google's code scanner, and made or found in a picture with ZXing (Apache-2.0).
- The looks a scan can have are `apps/pdfcraft-mobile/src/filter.rs`. All but Original even out the light and sharpen;
  new pages open in Clean. Black & white enlarges small pictures first, so that letters keep smooth edges.
  Google's scanner lets no app choose its resolution or JPEG quality.
- `update/` looks at this repository's latest release when the app starts; see Releasing.
- `backup/` signs in with Google and copies documents to a "PDF Craft backup" folder in the person's Drive. It asks
  for the `drive.file` permission only, so it can see only the files it made. Nothing is ever deleted from Drive:
  a document deleted for good in the app is only marked there, so that no phone restores it. Folders, tags and favourites
  travel as properties of the files.

## Building

Needs JDK 17 or later, the Android SDK (platform 36), an NDK in `ANDROID_NDK_HOME`, and Rust with
`rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`.

```sh
android/build-core.sh            # the PDF core, for all three processor types
cd android && ./gradlew assembleRelease
```

`.github/workflows/android.yml` does the same on every pull request and keeps the APK as an artifact.

## Signing

A release APK is signed when `PDFCRAFT_KEYSTORE` (a file, key alias `pdfcraft`) and `PDFCRAFT_KEYSTORE_PASSWORD` are
set; in GitHub Actions they come from the secrets `ANDROID_KEYSTORE_BASE64` and `ANDROID_KEYSTORE_PASSWORD`. Keep the key:
Android installs an update only when it is signed with the same one, and Google sign-in is tied to it.

## Releasing

In GitHub: Actions, Android, Run workflow, branch `main`, tick "Release". When the build and the device tests pass, the
signed APK becomes the release `android-<build number>`, with `android-update.json` describing it.

The app looks for a newer release each time it starts. On a connection that costs nothing it downloads the APK by itself;
on mobile data it offers to. It keeps the APK only if its size and SHA-256 match the description, then shows an Install
button. Android asks the person to confirm, and the first time to allow PDF Craft to install apps. (Since Android 12 an app that
installed itself can update without asking, through `PackageInstaller`; this one always asks.) Builds from before this feature have to be updated by hand once.

The app reads whatever GitHub calls the latest release, so a desktop release published here later would hide the Android
one until the next Android release.

## Google sign-in

Google accepts sign-in only from a registered app. Once, in [Google Cloud](https://console.cloud.google.com/):

1. Create a project and turn on the Google Drive API.
2. Fill in the consent screen (audience: External) and add the scope `.../auth/drive.file`.
3. Create an OAuth client of type Android with the package name `com.arvindbhosale.pdfcraft` and the SHA-1 fingerprint
   of the signing key (`keytool -list -v -keystore <file> -alias pdfcraft`).
4. Publish the app (Google Auth Platform, Audience). `drive.file` is not a sensitive scope, so it needs no review. If it
   stays in testing, only listed test users can sign in, and Google ends their sign-in after seven days.

No client ID or secret goes into the app.
