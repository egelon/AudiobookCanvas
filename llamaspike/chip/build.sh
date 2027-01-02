#!/bin/bash
# build.sh <hexagon sdk folder> <android sdk folder> [parallel jobs] : the engine WITH the phone's AI chip, into chip/out/arm64-v8a.
# build.gradle then packages that folder in place of its own CMake build (see ../README.md, "The AI chip").
# Outside Gradle on purpose: it needs Qualcomm's Hexagon SDK (linux x86-64:
# https://github.com/snapdragon-toolchain/hexagon-sdk/releases, v6.7.0.0) and CMake 3.22.2+, which a normal build must not need.
set -e
HEX=$(realpath "$1"); AND=$(realpath "$2"); JOBS=${3:-2}; cd "$(dirname "$0")"
NDK=$AND/ndk/27.2.12479018; NJ=$AND/cmake/3.22.1/bin/ninja; CM=${CMAKE:-cmake}; B=${CHIP_BUILD_DIR:-$PWD/build}; OUT=$PWD/out/arm64-v8a
$CM -S ../src/main/cpp -B "$B" -G Ninja -DCMAKE_MAKE_PROGRAM=$NJ -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DLLAMASPIKE_CHIP=ON -DHEXAGON_SDK_ROOT="$HEX" -DHEXAGON_TOOLS_ROOT="$HEX/tools/HEXAGON_Tools/21.0.04" -DPREBUILT_LIB_DIR=android_aarch64
$CM --build "$B" --target llamaspike htp-v79 htp-v81 htp-v85 -j "$JOBS"
rm -rf "$OUT"; mkdir -p "$OUT"; $NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded -o "$OUT/libllamaspike.so" "$B/libllamaspike.so"
find "$B" -name "libggml-htp-v*.so" -exec cp {} "$OUT/" \;
# What it was made from: build.gradle refuses a library that is older than the source.
cat ../src/main/cpp/CMakeLists.txt ../src/main/cpp/llama_spike_jni.cpp | tr -d '\r' | sha256sum | cut -c1-64 > out/SOURCE.sha256
ls -la "$OUT"
