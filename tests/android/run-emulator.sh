#!/usr/bin/env bash
# CI-only disposable Android 15 emulator; installs Google SDK components with no device/account data.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to a disposable SDK location}"
export ANDROID_HOME="$ANDROID_SDK_ROOT"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
mkdir -p "$ANDROID_HOME/cmdline-tools" "$ANDROID_AVD_HOME"
tmp="$(mktemp -d)"
pid=""
cleanup() {
  set +e
  adb logcat -d -s LorevelinTest LorevelinOrt AndroidRuntime chromium > native-logcat.txt 2>&1 || true
  if [[ -n "$pid" ]]; then adb emu kill >/dev/null 2>&1 || kill "$pid" >/dev/null 2>&1 || true; fi
  rm -rf "$tmp"
}
trap cleanup EXIT
archive=commandlinetools-linux-17093898_latest.zip
curl --fail --location --retry 3 "https://dl.google.com/android/repository/$archive" -o "$tmp/$archive"
echo "004febf4fc1c08a429c3a8bb9811ce5b48c69652  $tmp/$archive" | sha1sum -c -
unzip -q "$tmp/$archive" -d "$tmp/sdk"
mv "$tmp/sdk/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
set +o pipefail
yes | sdkmanager --sdk_root="$ANDROID_HOME" --licenses > "$tmp/licenses.log"
license_result="${PIPESTATUS[1]}"
set -o pipefail
test "$license_result" -eq 0
sdkmanager --sdk_root="$ANDROID_HOME" --install "platform-tools" "emulator" "system-images;android-35;google_apis;x86_64"
echo no | avdmanager create avd --force --name lorevelin-ci --package "system-images;android-35;google_apis;x86_64" --abi x86_64
if [[ -c /dev/kvm ]]; then
  sudo chmod a+rw /dev/kvm
  emulator -accel-check
  accel=(-accel on)
else
  echo "KVM not exposed; using software emulation"
  accel=(-accel off)
fi
emulator -avd lorevelin-ci -cores 2 -memory 3072 -no-window -gpu swiftshader_indirect -no-snapshot -no-boot-anim -no-audio "${accel[@]}" > native-emulator.log 2>&1 &
pid=$!
timeout 600 adb wait-for-device
deadline=$((SECONDS+600))
until [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
  kill -0 "$pid" || { tail -100 native-emulator.log; exit 1; }
  (( SECONDS < deadline )) || { echo "Emulator boot timed out"; tail -100 native-emulator.log; exit 1; }
  sleep 5
done
adb shell input keyevent 82
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell dumpsys webviewupdate | tee native-webview.txt
adb install ci-artifacts/Lorevelin-debug.apk
adb install ci-artifacts/Lorevelin-test.apk
adb shell pm clear org.beuke.localreader
# Disable the emulator's network to prove that pasted text and the voice work offline.
adb shell svc wifi disable
adb shell svc data disable
# Sample the main app and its WebView renderers while instrumentation runs.
# PSS accounts for each process's proportional shared pages.
(
  while true; do
    total=0
    while read -r pid name; do
      [[ "$name" == org.beuke.localreader || "$name" == com.google.android.webview:sandboxed_process* ]] || continue
      pss=$(adb shell dumpsys meminfo "$pid" 2>/dev/null | awk '/TOTAL PSS:/ {print $3; exit}' | tr -d '\r' || true)
      if [[ "$pss" =~ ^[0-9]+$ ]]; then total=$((total+pss)); fi
    done < <(adb shell ps -A -o PID,NAME | tr -d '\r')
    if ((total>0)); then echo "$total" >> native-memory-pss-kib.txt; fi
    sleep 2
  done
) &
monitor=$!
set +e
timeout 650 adb shell am instrument -w -r org.beuke.localreader.test/org.beuke.localreader.test.ReaderInstrumentation | tee native-integration.txt
test_result="${PIPESTATUS[0]}"
kill "$monitor" 2>/dev/null || true
set -e
[[ "$test_result" == 0 ]]
if [[ -s native-memory-pss-kib.txt ]]; then
  peak=$(sort -n native-memory-pss-kib.txt | tail -1)
  echo "Peak sampled app and WebView PSS: $peak KiB"
  (( peak <= 2097152 ))
else
  echo 'Memory sample unavailable; no memory claim can be made.'
fi
grep -q LOREVELIN_NATIVE_INTEGRATION_PASS native-integration.txt
! grep -q LOREVELIN_NATIVE_INTEGRATION_FAIL native-integration.txt
