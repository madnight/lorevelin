#!/usr/bin/env bash
# CI-only disposable Android 15 emulator; installs Google SDK components with no device/account data.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to a disposable SDK location}"
export ANDROID_HOME="$ANDROID_SDK_ROOT"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
mkdir -p "$ANDROID_HOME/cmdline-tools" "$ANDROID_AVD_HOME"
tmp="$(mktemp -d)"
pid=""
cleanup() {
  set +e
  adb logcat -d -s LorevelinKotlinTest AndroidRuntime MediaSessionService LorevelinSaT LorevelinBenchmark > native-logcat.txt 2>&1 || true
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
if [[ -n "${BENCHMARK_REPETITIONS:-}" ]]; then
  export BENCHMARK_ACCELERATION="${accel[1]}"
  bash scripts/run-tts-benchmark.sh
  exit 0
fi
if [[ -n "${RELEASE_SMOKE_APK:-}" ]]; then
  if [[ -n "${RELEASE_PREVIOUS_APK:-}" ]]; then
    bash scripts/check-production-upgrade.sh "$RELEASE_PREVIOUS_APK" "$RELEASE_SMOKE_APK"
  else
    adb install "$RELEASE_SMOKE_APK"
  fi
  adb shell svc wifi disable
  adb shell svc data disable
  adb shell am start -W -n org.beuke.localreader/org.beuke.localreader.ReaderActivity | tee native-release-launch.txt
  grep -q 'Status: ok' native-release-launch.txt
  deadline=$((SECONDS+45))
  while true; do
    adb shell uiautomator dump /sdcard/lorevelin-release-ui.xml >/dev/null 2>&1 || true
    adb shell cat /sdcard/lorevelin-release-ui.xml > native-release-ui.xml || true
    if grep -Fq 'org.beuke.localreader' native-release-ui.xml && grep -Fq 'Lorevelin' native-release-ui.xml; then break; fi
    (( SECONDS < deadline )) || { cat native-release-ui.xml; echo 'Production UI did not appear'; exit 1; }
    sleep 2
  done
  adb shell pidof org.beuke.localreader | grep -q '[0-9]'
  if adb logcat -d -s AndroidRuntime | grep -Fq 'Process: org.beuke.localreader,'; then
    echo 'Production APK crashed'; exit 1
  fi
  echo 'Signed production APK installed and launched offline.'
  exit 0
fi
adb install kotlin-artifacts/Lorevelin-preview.apk
adb install kotlin-artifacts/Lorevelin-native-test.apk
adb shell pm clear org.beuke.localreader.preview
adb shell svc wifi disable
adb shell svc data disable
# Experimental comparison branch: run identical benchmark entry points in fresh app processes.
: > native-kitten-comparison.txt
for variant in nano mini nano mini nano mini; do
  adb shell pm clear org.beuke.localreader.preview | grep -Fx Success
  adb logcat -c
  timeout 300 adb shell am instrument -w -r \
    -e class 'org.beuke.localreader.TtsBenchmarkTest#benchmarkSelectedLanguage' \
    -e benchmarkLanguage en -e benchmarkRepetitions 3 -e benchmarkVariant "$variant" \
    org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner | tee native-kitten-instrumentation.txt
  grep -Fq 'OK (1 test)' native-kitten-instrumentation.txt
  adb logcat -d -v brief -s LorevelinBenchmark:I | grep 'RESULT {' | tee -a native-kitten-comparison.txt
done
exit 0
(
    while true; do
      pss=$(adb shell dumpsys meminfo org.beuke.localreader.preview 2>/dev/null | awk '/TOTAL PSS:/ {print $3; exit}' | tr -d '\r' || true)
      if [[ "$pss" =~ ^[0-9]+$ ]]; then echo "$pss" >> native-memory-pss-kib.txt; fi
      sleep 2
    done
) &
monitor=$!
set +e
if [[ "${SOAK_MINUTES:-0}" != "0" ]]; then
  timeout "$((SOAK_MINUTES * 60 + 300))" adb shell am instrument -w -r -e class org.beuke.localreader.IdleSoakTest -e soakMinutes "$SOAK_MINUTES" org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner | tee native-integration.txt
else
  timeout 1000 adb shell am instrument -w -r org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner | tee native-integration.txt
fi
rc="${PIPESTATUS[0]}"
kill "$monitor" 2>/dev/null || true
set -e
[[ "$rc" == 0 ]]
grep -q 'OK (' native-integration.txt
! grep -q 'FAILURES!!!' native-integration.txt
if [[ -s native-memory-pss-kib.txt ]];then
    peak=$(sort -n native-memory-pss-kib.txt | tail -1)
    echo "Peak sampled app PSS: $peak KiB"
    ((peak<=2097152))
fi
if [[ "${SOAK_MINUTES:-0}" == "0" ]]; then
    # Retain actual neural model metrics before the cold-resume phases clear logcat.
    adb logcat -d -s LorevelinBenchmark | grep -E 'SAT_RESULT|SAT_BOOK_RESULT' | tee native-sat-metrics.txt
    grep -q 'SAT_RESULT' native-sat-metrics.txt
    grep -q 'SAT_BOOK_RESULT' native-sat-metrics.txt
    adb exec-out run-as org.beuke.localreader.preview cat cache/native-reader.png > native-reader.png
    adb exec-out run-as org.beuke.localreader.preview cat cache/native-library.png > native-library.png
    adb exec-out run-as org.beuke.localreader.preview cat cache/native-settings.png > native-settings.png
    adb exec-out run-as org.beuke.localreader.preview cat cache/native-settings-voices.png > native-settings-voices.png
    # Use genuine separate app process lifetimes, not force-stop (which blocks media restart).
    adb shell am instrument -w -r -e class 'org.beuke.localreader.ColdResumeTest#seed' -e coldPhase seed org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner | tee native-cold-seed.txt
    grep -q 'OK (' native-cold-seed.txt
    adb shell input keyevent 3
    sleep 2
    adb shell am kill org.beuke.localreader.preview
    sleep 2
    if adb shell pidof org.beuke.localreader.preview | grep -q '[0-9]'; then echo 'App process did not stop'; exit 1; fi
    adb logcat -d -s LorevelinKotlinTest AndroidRuntime > native-before-cold-logcat.txt
    saved=$(grep 'COLD_SEED progress=' native-before-cold-logcat.txt | tail -1 | sed 's/.*progress=//')
    test -n "$saved"
    adb logcat -c
    adb shell input keyevent 126
    deadline=$((SECONDS+60))
    while true; do
      adb logcat -d -s LorevelinKotlinTest AndroidRuntime > native-cold-resume.txt
      if grep -q 'RESUME_CALLBACK' native-cold-resume.txt && grep -q 'PLAYING progress=' native-cold-resume.txt; then break; fi
      ((SECONDS < deadline)) || { cat native-cold-resume.txt; echo "Cold resume timed out"; exit 1; }
      sleep 1
    done
    actual=$(grep 'PLAYING progress=' native-cold-resume.txt | tail -1 | sed 's/.*progress=//')
    python3 -c 'import sys; assert float(sys.argv[2]) >= float(sys.argv[1])-.002' "$saved" "$actual"
    echo "Cold process resumed from $saved to $actual without opening Activity"
    adb shell input keyevent 127
    # Exercise screen-off media routing on every fast CI run before the long soak.
    timeout 240 adb shell am instrument -w -r -e class org.beuke.localreader.IdleSoakTest -e soakMinutes 1 org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner | tee native-short-idle.txt
    grep -q 'OK (' native-short-idle.txt
    ! grep -q 'FAILURES!!!' native-short-idle.txt
    # Measure idle release and cold reactivation on the same installed offline APK.
    adb logcat -c
    timeout 180 adb shell am instrument -w -r -e class 'org.beuke.localreader.TtsBenchmarkTest#benchmarkIdleMemoryAndReactivation' -e benchmarkIdleMemory true org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner | tee native-idle-memory.txt
    grep -q 'OK (' native-idle-memory.txt
    ! grep -q 'FAILURES!!!' native-idle-memory.txt
    adb logcat -d -s LorevelinBenchmark | tee native-idle-memory-metrics.txt
    grep -q 'IDLE_RESULT' native-idle-memory-metrics.txt
fi
