#!/usr/bin/env bash
# Runs the app's tests on the connected device, then starts the release APK in ./release, which
# has been through the code shrinker and so can fail where the debug build doesn't.
set -euo pipefail
cd "$(dirname "$0")/.."

(cd android && ./gradlew --no-daemon connectedDebugAndroidTest)

package=com.arvindbhosale.pdfcraft
mkdir -p device
build_tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
keytool -genkeypair -keystore device/test.keystore -storepass testing -alias test -keyalg RSA -dname CN=test -validity 2
"$build_tools/zipalign" -f -p 4 release/*.apk device/app.apk
"$build_tools/apksigner" sign --ks device/test.keystore --ks-pass pass:testing device/app.apk
rm device/test.keystore
adb uninstall "$package" || true
adb install device/app.apk
rm device/app.apk
adb logcat -c
adb shell am start -W -n "$package/.MainActivity"
sleep 8
adb exec-out screencap -p > device/release.png
adb logcat -d > device/logcat.txt
if ! adb shell pidof "$package"; then
    grep -A 30 "FATAL EXCEPTION" device/logcat.txt || true
    echo "the release app stopped" >&2
    exit 1
fi
