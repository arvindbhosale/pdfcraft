# PDF Craft for Android

A native app (Kotlin, Jetpack Compose) over PdfCraft's Rust PDF code: scan pages with the camera, clean them up,
save them as a PDF, open PDFs, sign them, share as PDF, JPEG or PNG, and back up to Google Drive.

It is not the desktop interface: that is built for a mouse and keyboard. The desktop editing tools are not in the app.

## How it fits together

- `apps/pdfcraft-mobile` is the PDF core: drawing pages, making a PDF from pictures, scan filters. It is a small
  program inside the APK (`libpdfcraft_mobile.so`), which `core/PdfCore.kt` starts once per request. There is no JNI,
  because the workspace forbids `unsafe`, and a PDF that crashes the core doesn't take the app with it.
- Scanning uses Google's ML Kit document scanner (edge detection, cropping, its own touch-up). Phones without it get
  the camera app or the gallery instead.
- Signing is the desktop engine's (`apps/pdfcraft-mobile/src/signing.rs`): a drawn signature goes on the page as ink, a
  digital one is made with a certificate the person creates in the app or brings as a .p12 file. The certificate file
  stays in the app's private storage, locked with its password, which is asked for each time and never stored. A
  signed copy is a new document. Certificates on USB tokens or smart cards don't work.
- `backup/` signs in with Google and copies documents to a "PDF Craft backup" folder in the person's Drive. It asks
  for the `drive.file` permission only, so it can see only the files it made. Nothing is ever deleted from Drive.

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

## Google sign-in

Google accepts sign-in only from a registered app. Once, in [Google Cloud](https://console.cloud.google.com/):

1. Create a project and turn on the Google Drive API.
2. Fill in the consent screen (audience: External) and add the scope `.../auth/drive.file`.
3. Create an OAuth client of type Android with the package name `com.arvindbhosale.pdfcraft` and the SHA-1 fingerprint
   of the signing key (`keytool -list -v -keystore <file> -alias pdfcraft`).
4. Publish the app (Google Auth Platform, Audience). `drive.file` is not a sensitive scope, so it needs no review. If it
   stays in testing, only listed test users can sign in, and Google ends their sign-in after seven days.

No client ID or secret goes into the app.
