#!/bin/sh
# Builds clang + lld (LLVM 18.1.8) that run ON an arm64 Android device, for the on-device builder.
#   build-llvm.sh <llvm-project source> <work dir> <NDK> <cmake dir> <ninja>
# Output: <work>/install-android/bin/{clang-18,lld} (static libc++, no zlib/zstd/xml/terminfo).
set -eu
SRC=$1 W=$2 NDK=$3 CMAKE=$4/bin/cmake NINJA=$5
JOBS=${JOBS:-6}
mkdir -p "$W"

# 1. Host tablegen tools.
if [ ! -x "$W/host/bin/clang-tblgen" ]; then
  "$CMAKE" -S "$SRC/llvm" -B "$W/host" -G Ninja -DCMAKE_MAKE_PROGRAM="$NINJA" -DCMAKE_BUILD_TYPE=Release \
    -DLLVM_ENABLE_PROJECTS=clang -DLLVM_TARGETS_TO_BUILD=AArch64 -DLLVM_INCLUDE_TESTS=OFF \
    -DLLVM_INCLUDE_BENCHMARKS=OFF -DLLVM_INCLUDE_EXAMPLES=OFF -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ -DCMAKE_CXX_FLAGS="-include cstdint"
  "$NINJA" -C "$W/host" -j "$JOBS" llvm-tblgen clang-tblgen
fi

# 2. clang + lld for aarch64 Android.
"$CMAKE" -S "$SRC/llvm" -B "$W/android" -G Ninja -DCMAKE_MAKE_PROGRAM="$NINJA" -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-30 -DANDROID_STL=c++_static -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_INSTALL_PREFIX="$W/install-android" \
  -DLLVM_ENABLE_PROJECTS="clang;lld" -DLLVM_TARGETS_TO_BUILD=AArch64 \
  -DLLVM_HOST_TRIPLE=aarch64-linux-android30 -DLLVM_DEFAULT_TARGET_TRIPLE=aarch64-linux-android30 \
  -DLLVM_TABLEGEN="$W/host/bin/llvm-tblgen" -DCLANG_TABLEGEN="$W/host/bin/clang-tblgen" \
  -DLLVM_NATIVE_TOOL_DIR="$W/host/bin" \
  -DLLVM_ENABLE_ZLIB=OFF -DLLVM_ENABLE_ZSTD=OFF -DLLVM_ENABLE_LIBXML2=OFF -DLLVM_ENABLE_TERMINFO=OFF \
  -DLLVM_ENABLE_LIBEDIT=OFF -DLLVM_ENABLE_LIBPFM=OFF -DLLVM_INCLUDE_TESTS=OFF -DLLVM_INCLUDE_BENCHMARKS=OFF \
  -DLLVM_INCLUDE_EXAMPLES=OFF -DLLVM_INCLUDE_DOCS=OFF -DLLVM_BUILD_TOOLS=OFF -DLLVM_INCLUDE_UTILS=OFF \
  -DCLANG_ENABLE_ARCMT=OFF -DCLANG_ENABLE_STATIC_ANALYZER=OFF -DCLANG_BUILD_TOOLS=OFF \
  -DCLANG_PLUGIN_SUPPORT=OFF -DLLVM_ENABLE_PLUGINS=OFF \
  -DCMAKE_EXE_LINKER_FLAGS="-static-libstdc++" -DLLVM_ENABLE_LTO=OFF
"$NINJA" -C "$W/android" -j "$JOBS" clang lld clang-resource-headers
mkdir -p "$W/install-android/bin"
STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
"$STRIP" -o "$W/install-android/bin/clang" "$W/android/bin/clang-18"
"$STRIP" -o "$W/install-android/bin/lld" "$W/android/bin/lld"
cp -r "$W/android/lib/clang" "$W/install-android/lib-clang"
echo "built: $W/install-android"
