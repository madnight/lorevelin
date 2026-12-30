#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
archive=commandlinetools-linux-17093898_latest.zip
curl --fail --location --retry 3 "https://dl.google.com/android/repository/$archive" -o "$tmp/$archive"
echo "004febf4fc1c08a429c3a8bb9811ce5b48c69652  $tmp/$archive" | sha1sum -c -
unzip -q "$tmp/$archive" -d "$tmp/sdk"
mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
mv "$tmp/sdk/cmdline-tools" "$ANDROID_SDK_ROOT/cmdline-tools/latest"
sdkmanager="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
set +o pipefail
yes | "$sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" --licenses > "$tmp/licenses.log"
accepted="${PIPESTATUS[1]}"
set -o pipefail
test "$accepted" -eq 0
"$sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" --install "platforms;android-35" "build-tools;35.0.0" "platform-tools" "ndk;27.2.12479018"
