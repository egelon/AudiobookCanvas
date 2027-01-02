#!/bin/bash
# build.sh <hexagon sdk folder> <android sdk folder> [parallel jobs] : builds the native half of :npuspike into native/out/arm64-v8a.
# Outside Gradle on purpose: it needs Qualcomm's Hexagon SDK (linux x86-64:
# https://github.com/snapdragon-toolchain/hexagon-sdk/releases, v6.7.0.0), which a normal build must not need.
set -e
HEX=$(realpath "$1"); AND=$(realpath "$2"); JOBS=${3:-2}; cd "$(dirname "$0")"
NDK=$AND/ndk/27.2.12479018; NJ=$AND/cmake/3.22.1/bin/ninja; CM=${CMAKE:-cmake}; B=${NPU_BUILD_DIR:-$PWD/build}; OUT=$PWD/out/arm64-v8a   # the chip-side build needs CMake 3.22.2+, newer than the Android SDK's
$CM -S . -B "$B" -G Ninja -DCMAKE_MAKE_PROGRAM=$NJ -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DHEXAGON_SDK_ROOT="$HEX" -DHEXAGON_TOOLS_ROOT="$HEX/tools/HEXAGON_Tools/21.0.04" -DPREBUILT_LIB_DIR=android_aarch64
$CM --build "$B" --target npuspike htp-v79 htp-v81 htp-v85 -j "$JOBS"
mkdir -p "$OUT"; $NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded -o "$OUT/libnpuspike.so" "$B/libnpuspike.so"
find "$B" -name "libggml-htp-v*.so" -exec cp {} "$OUT/" \;
ls -la "$OUT"
