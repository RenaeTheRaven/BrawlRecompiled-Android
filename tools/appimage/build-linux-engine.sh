#!/usr/bin/env bash
# Linux engine for the AppImage, from this tree's translation (wiicompiled/generated, made by the Android or
# Windows build) and runtime. SDL3 and abseil are built in, and the libm functions glibc 2.43+ re-versioned
# are pinned to their old versions (glibc_compat.c), so the engine runs on older distros and SteamOS.
#   bash tools/appimage/build-linux-engine.sh [--jobs N]     -> wiicompiled/linux-build/WiiCompiled
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
jobs=3
[[ ${1:-} == --jobs ]] && jobs=$2
cmake=${CMAKE:-$HOME/dev/brawl-android-tools/cmake-4.3.3-linux-x86_64/bin/cmake}
ninja=${NINJA:-$HOME/dev/brawl-android-tools/bin/ninja}
build=$root/wiicompiled/linux-build
mkdir -p "$build"

compat=$build/glibc_compat.o
clang -O2 -fPIC -c "$root/tools/appimage/glibc_compat.c" -o "$compat"
wrap=""
for f in acosf acoshf asinf atan2f atanhf coshf cosh sinhf sinh sqrtf log10f; do wrap+=" -Wl,--wrap=$f"; done

"$cmake" -S "$root/wiicompiled/runtime" -B "$build" -G Ninja -DCMAKE_MAKE_PROGRAM="$ninja" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ -DCMAKE_ASM_COMPILER=clang \
    -DCMAKE_AR="$(command -v llvm-ar)" -DCMAKE_RANLIB="$(command -v llvm-ranlib)" -DCMAKE_LINKER_TYPE=LLD \
    "-DCMAKE_EXE_LINKER_FLAGS=-static-libstdc++ -static-libgcc $compat$wrap -lm" \
    -DAURORA_SDL3_PROVIDER=vendor -DCMAKE_DISABLE_FIND_PACKAGE_absl=ON -DCMAKE_DISABLE_FIND_PACKAGE_SDL3=ON \
    -DMKW_TRANSLATED_COMPILE_JOBS="$jobs"
"$cmake" --build "$build" --target WiiCompiled --parallel "$jobs"

# Portability check: the newest glibc the engine needs, and no shared libraries outside the base system.
need=$(objdump -T "$build/WiiCompiled" | grep -oE 'GLIBC_[0-9.]+' | sort -Vu | tail -1)
echo "DONE: $build/WiiCompiled (needs $need)"
readelf -d "$build/WiiCompiled" | sed -nE 's/.*NEEDED.*\[(.*)\]/  needs \1/p'
