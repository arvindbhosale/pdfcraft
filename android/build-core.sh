#!/usr/bin/env bash
# Builds PdfCraft's PDF core (apps/pdfcraft-mobile) for Android into app/src/main/jniLibs.
#
# Needs the Android NDK (ANDROID_NDK_HOME) and the Rust targets
#   rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
# Usage: android/build-core.sh [abi...]   (default: arm64-v8a armeabi-v7a x86_64)
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
: "${ANDROID_NDK_HOME:?set it to the Android NDK folder}"
tools=$(echo "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin)
min_sdk=26 # keep equal to minSdk in app/build.gradle.kts

[ $# -gt 0 ] || set -- arm64-v8a armeabi-v7a x86_64
for abi in "$@"; do
    case $abi in
        arm64-v8a) target=aarch64-linux-android clang=aarch64-linux-android ;;
        armeabi-v7a) target=armv7-linux-androideabi clang=armv7a-linux-androideabi ;;
        x86_64) target=x86_64-linux-android clang=x86_64-linux-android ;;
        *) echo "unknown ABI $abi" >&2; exit 2 ;;
    esac
    name=$(echo "$target" | tr a-z- A-Z_)
    export "CARGO_TARGET_${name}_LINKER=$tools/$clang$min_sdk-clang"
    # The cryptography library is C: its build asks for the compiler by these names.
    export "CC_${target//-/_}=$tools/$clang$min_sdk-clang" "CXX_${target//-/_}=$tools/$clang$min_sdk-clang++" "AR_${target//-/_}=$tools/llvm-ar"
    # Phones with 16 KB memory pages can't load a program laid out for 4 KB ones.
    export "CARGO_TARGET_${name}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384 -C strip=symbols"
    (cd "$here/.." && cargo build --locked --release -p pdfcraft-mobile --target "$target")
    mkdir -p "$here/app/src/main/jniLibs/$abi"
    # Android extracts only files named lib*.so, whatever they hold.
    cp "$here/../target/$target/release/pdfcraft-mobile" "$here/app/src/main/jniLibs/$abi/libpdfcraft_mobile.so"
done
