#!/usr/bin/env bash
# Stages the Android native build (wiicompiled/android-build) into the Gradle project, replacing the
# tools/stage-android.ps1 that wiicompiled/android/app/build.gradle mentions but the repo doesn't ship.
#   jniLibs/arm64-v8a/libmain.so  the recompiled game (stripped)
#   assets/runtime/               DSP coefficient ROM, CA bundle, Wii bootstrap NAND; the app unpacks
#                                 these to internal storage and passes WIICOMPILED_RUNTIME_DIR.
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
build=$root/wiicompiled/android-build
native=$root/wiicompiled/android/native
ndk=${ANDROID_NDK:-$HOME/Android/Sdk/ndk/27.2.12479018}
strip=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip

[[ -f $build/libmain.so ]] || { echo "no $build/libmain.so: build the WiiCompiled target first" >&2; exit 1; }
rm -rf "$native"
mkdir -p "$native/jniLibs/arm64-v8a" "$native/assets/runtime"
"$strip" --strip-unneeded -o "$native/jniLibs/arm64-v8a/libmain.so" "$build/libmain.so"
# libmain.so links libpng as a shared library, which Android doesn't have: ship the one the build made.
"$strip" --strip-unneeded -o "$native/jniLibs/arm64-v8a/libpng16.so" "$build/_deps/png-build/libpng16.so"
cp "$build/dsp_coef.bin" "$build/cacert.pem" "$native/assets/runtime/"
[[ -d $build/wii_bootstrap ]] && cp -r "$build/wii_bootstrap" "$native/assets/runtime/"
cp "$root/tools/cheats-RSBE01.ini" "$native/assets/runtime/default-cheats.ini"
ls -la "$native/jniLibs/arm64-v8a" "$native/assets/runtime"
