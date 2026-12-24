#!/usr/bin/env bash
# Local developer build, using the existing US checkout's translator and downloaded Android dependencies.
# Run stage_pal.py first. The result includes translated game code and stays local.
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
src=$root/wiicompiled
out=$(realpath "${1:?Pass the output directory created by stage_pal.py}")
wc=$out/wiicompiled
project=projects/brawl/recomp.yml
jobs=${JOBS:-8}
ndk=${ANDROID_NDK:-$HOME/Android/Sdk/ndk/27.2.12479018}
cli=$src/translator/src/Translator.Cli/bin/Release/net8.0/Translator.Cli.dll
cd "$wc"
[[ "$wc" != "$src" && -f "$cli" ]] && grep -q '^  game_id: RSBP01$' "$project" || {
    echo "Expected an isolated PAL tree and a built .NET 8 translator" >&2
    exit 1
}
if [[ ${2:-} != --package-only ]]; then
    dotnet "$cli" translate-recursive 0x8000403C --project "$project" --outdir generated/functions \
        --output-metadata generated/base_translation_output.json --production-source-bundle generated/base_translation_sources.bin \
        --no-function-files --no-state-free-abi --data-in-text projects/brawl/resident_data_ranges.txt --prune-stale --threads "$jobs"
    dotnet "$cli" generate-data-init --project "$project"
    dotnet "$cli" emit-build-shards --project "$project" --base-metadata generated/base_translation_output.json \
        --base-functions-dir generated/functions --native-source-dir runtime/src --out generated/build_shards --base-shards 600
    mkdir -p android-build/_deps
    for dep in "$src"/android-build/_deps/*-src; do
        if [[ ! -d android-build/_deps/${dep##*/} ]]; then
            cp -a "$dep" android-build/_deps/
        fi
    done
    cmake -S runtime -B android-build -G Ninja -DCMAKE_MAKE_PROGRAM="$(command -v ninja)" \
        -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a \
        -DANDROID_PLATFORM=android-30 -DCMAKE_BUILD_TYPE=Release -DMKW_TRANSLATED_COMPILE_JOBS="$jobs" \
        -DCMAKE_POLICY_VERSION_MINIMUM=3.5 -DAURORA_DAWN_PROVIDER=package -DFETCHCONTENT_FULLY_DISCONNECTED=ON
    cmake --build android-build --target WiiCompiled -j "$jobs"
fi
strip=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
native=$out/native
libs=$native/jniLibs/arm64-v8a
assets=$native/assets/runtime
mkdir -p "$libs" "$assets"
"$strip" --strip-unneeded -o "$libs/libmain.so" android-build/libmain.so
"$strip" --strip-unneeded -o "$libs/libpng16.so" android-build/_deps/png-build/libpng16.so
cp android-build/{dsp_coef.bin,cacert.pem} "$assets/"
cp -r android-build/wii_bootstrap "$assets/"
# No RSBE01 cheat list in the PAL build.
cp "$project" "$native/RSBP01"
cd "$src/android"
gradle --offline --no-daemon --max-workers=2 assembleRelease -PpersonalBuild -PpalNative="$native"
cp "$native/gradle-build/outputs/apk/release/app-release.apk" "$out/Brawl-PAL-local.apk"
echo "Private game build: $out/Brawl-PAL-local.apk"
