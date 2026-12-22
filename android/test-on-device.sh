#!/usr/bin/env bash
# Runs the app's tests on the connected device from the APKs in ./test-apks, then starts the release
# APK in ./release, which has been through the code shrinker and so can fail where the debug build
# doesn't. It installs what was already built, so the tests need no Gradle and no downloads.
set -euo pipefail
cd "$(dirname "$0")/.."

package=com.arvindbhosale.pdfcraft
shots=/sdcard/Android/media/$package/shots
mkdir -p device
adb install test-apks/debug/*.apk
adb install test-apks/androidTest/debug/*.apk
adb logcat -c || true # Android 8 sometimes refuses, and older lines do no harm
adb shell am instrument -w -e additionalTestOutputDir "$shots" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee device/tests.txt
adb logcat -d > device/tests-logcat.txt
adb pull "$shots" device/ || true
# `am instrument` succeeds even when tests fail; only its report tells.
if ! grep -q "^OK (" device/tests.txt; then
    echo "the tests failed on the device" >&2
    exit 1
fi

build_tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
keytool -genkeypair -keystore device/test.keystore -storepass testing -alias test -keyalg RSA -dname CN=test -validity 2
"$build_tools/zipalign" -f -p 4 release/*.apk device/app.apk
"$build_tools/apksigner" sign --ks device/test.keystore --ks-pass pass:testing device/app.apk
rm device/test.keystore
adb uninstall "$package" || true
adb install device/app.apk
rm device/app.apk
adb logcat -c || true # Android 8 sometimes refuses, and older lines do no harm
adb shell am start -W -n "$package/.MainActivity"
sleep 8
adb exec-out screencap -p > device/release.png
adb logcat -d > device/logcat.txt
if ! adb shell pidof "$package"; then
    grep -A 30 "FATAL EXCEPTION" device/logcat.txt || true
    echo "the release app stopped" >&2
    exit 1
fi
