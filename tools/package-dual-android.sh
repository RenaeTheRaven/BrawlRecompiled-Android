#!/usr/bin/env bash
# Package two locally staged engines. Only for the owner of both game discs.
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
us="$root/wiicompiled/android/native"
pal=$(realpath "${1:?Pass a PAL build directory containing native/}")/native
grep -q '^  game_id: RSBP01$' "$pal/RSBP01"
out=$(mktemp -d "$(dirname "$pal")/dual.XXXXXXXX")
libs=jniLibs/arm64-v8a
mkdir -p "$out/$libs" "$out/assets"
cp "$us/$libs/libmain.so" "$us/$libs/libpng16.so" "$out/$libs/"
cp "$pal/$libs/libmain.so" "$out/$libs/libpal.so"
cp -r "$us/assets/runtime" "$out/assets/runtime"
cp -r "$pal/assets/runtime" "$out/assets/runtime-pal"
cd "$root/wiicompiled/android"
gradle --offline --no-daemon --max-workers=2 assembleRelease -PpersonalBuild -PdualNative="$out"
cp "$out/gradle-build/outputs/apk/release/app-release.apk" "$out/Brawl-Dual-local.apk"
echo "Private dual-region build: $out/Brawl-Dual-local.apk"
