#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
ndk="${ANDROID_NDK_HOME:-$ANDROID_SDK_ROOT/ndk/27.2.12479018}"
test -f "$ndk/build/cmake/android.toolchain.cmake"
test -d native-app/build/generated/espeak-source
for abi in arm64-v8a x86_64; do
  out="native-app/build/generated/espeak-build/$abi"
  dest="native-app/build/generated/native-libs/$abi"
  cmake -S native-app/src/main/cpp -B "$out" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static
  cmake --build "$out" --target lorevelin_espeak lorevelin_sentencepiece -j 4
  mkdir -p "$dest"
  cp "$out/liblorevelin_espeak.so" "$out/liblorevelin_sentencepiece.so" "$dest/"
done
