#!/usr/bin/env bash
# Exact Android 35 platform revision and build tools used for the APK.
set -euo pipefail
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT before running}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
base=https://dl.google.com/android/repository
download() {
  local name="$1" sha="$2" where="$3"
  curl --fail --location --retry 3 "$base/$name" -o "$tmp/$name"
  echo "$sha  $tmp/$name" | sha1sum -c -
  unzip -q "$tmp/$name" -d "$tmp/$where"
}
download platform-35_r02.zip 0bb560a90a7a2cbd0dd8348224d518b638fe7949 platform
download build-tools_r35_linux.zip 2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc tools
platform="$(find "$tmp/platform" -type f -name android.jar -print -quit)"
tools="$(find "$tmp/tools" -type f -name aapt2 -print -quit)"
test -n "$platform" && test -n "$tools"
mkdir -p "$ANDROID_SDK_ROOT/platforms" "$ANDROID_SDK_ROOT/build-tools"
mv "$(dirname "$platform")" "$ANDROID_SDK_ROOT/platforms/android-35"
mv "$(dirname "$tools")" "$ANDROID_SDK_ROOT/build-tools/35.0.0"
test -x "$ANDROID_SDK_ROOT/build-tools/35.0.0/aapt2"
test -x "$ANDROID_SDK_ROOT/build-tools/35.0.0/apksigner"
