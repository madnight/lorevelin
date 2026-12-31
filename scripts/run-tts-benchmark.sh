#!/usr/bin/env bash
# Called with a fresh disposable emulator booted by run-kotlin-emulator.sh.
set -euo pipefail
: "${BENCHMARK_REPETITIONS:?Set BENCHMARK_REPETITIONS}"
[[ "$BENCHMARK_REPETITIONS" =~ ^(3|5|10)$ ]]
: "${GITHUB_SHA:?Set the benchmark source SHA}"
: "${GITHUB_RUN_ID:?Set the benchmark run ID}"
: "${BENCHMARK_ACCELERATION:?Set emulator acceleration mode}"
mkdir -p benchmark-artifacts
adb install kotlin-artifacts/Lorevelin-preview.apk
adb install kotlin-artifacts/Lorevelin-native-test.apk
adb shell svc wifi disable
adb shell svc data disable
export BENCHMARK_ANDROID_VERSION=$(adb shell getprop ro.build.version.release | tr -d '\r')
export BENCHMARK_API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
export BENCHMARK_ABI=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
export BENCHMARK_HOST_CPU=$(lscpu | awk -F: '/^Model name:/{sub(/^[[:space:]]+/,"",$2);print $2;exit}')
python3 - <<'PY'
import datetime,json,os,pathlib
meta=dict(date_utc=datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='seconds'),
          commit=os.environ['GITHUB_SHA'],run_id=os.environ['GITHUB_RUN_ID'],
          android_version=os.environ['BENCHMARK_ANDROID_VERSION'],api=int(os.environ['BENCHMARK_API']),
          abi=os.environ['BENCHMARK_ABI'],host_cpu=os.environ['BENCHMARK_HOST_CPU'],
          acceleration=os.environ['BENCHMARK_ACCELERATION'],cores=2,ram_mib=3072,
          repetitions=int(os.environ['BENCHMARK_REPETITIONS']))
pathlib.Path('benchmark-artifacts/environment.json').write_text(json.dumps(meta,indent=2)+'\n')
PY
: > benchmark-artifacts/measurements.jsonl
for lang in en de es it pt ru hi fr; do
    # Each language starts from fresh app-private storage and a new process.
    adb shell pm clear org.beuke.localreader.preview | grep -Fx Success
    adb logcat -c
    timeout 240 adb shell am instrument -w -r \
        -e class org.beuke.localreader.TtsBenchmarkTest \
        -e benchmarkLanguage "$lang" -e benchmarkRepetitions "$BENCHMARK_REPETITIONS" \
        org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner \
        | tee "benchmark-artifacts/instrumentation-$lang.txt"
    grep -Fq 'OK (1 test)' "benchmark-artifacts/instrumentation-$lang.txt"
    ! grep -Fq 'FAILURES!!!' "benchmark-artifacts/instrumentation-$lang.txt"
    adb logcat -d -v brief -s LorevelinBenchmark:I > "benchmark-artifacts/logcat-$lang.txt"
    grep 'RESULT {' "benchmark-artifacts/logcat-$lang.txt" | sed 's/^.*RESULT //' >> benchmark-artifacts/measurements.jsonl
    echo "Benchmark completed for $lang"
done
adb shell pm clear org.beuke.localreader.preview | grep -Fx Success
adb logcat -c
timeout 360 adb shell am instrument -w -r \
    -e class 'org.beuke.localreader.PlaybackServiceTest#benchmarkPlaybackContinuity' \
    -e benchmarkPlayback true \
    org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner \
    | tee benchmark-artifacts/instrumentation-playback.txt
grep -Fq 'OK (1 test)' benchmark-artifacts/instrumentation-playback.txt
! grep -Fq 'FAILURES!!!' benchmark-artifacts/instrumentation-playback.txt
adb logcat -d -v brief -s LorevelinBenchmark:I > benchmark-artifacts/logcat-playback.txt
grep 'PLAYBACK_RESULT {' benchmark-artifacts/logcat-playback.txt | sed 's/^.*PLAYBACK_RESULT //' > benchmark-artifacts/playback.json
python3 scripts/render-tts-benchmark.py benchmark-artifacts/measurements.jsonl \
    benchmark-artifacts/environment.json benchmark-artifacts/results.md --playback benchmark-artifacts/playback.json
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then cat benchmark-artifacts/results.md >> "$GITHUB_STEP_SUMMARY"; fi
cat benchmark-artifacts/results.md
