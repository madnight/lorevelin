# Idle voice memory

Lorevelin keeps one TTS graph session (Nano or Mini) and one voice embedding cached. It does not impose an
idle timer: real database-free resume latency and native allocator behavior vary by device. A
regular screen-off or UI-hidden callback is not treated as actual memory pressure.

On Android versions that supply background/critical memory trim callbacks, the app opportunistically
releases this session if playback and export are inactive and the native scheduler has no active or
queued requests. The scheduler records entire speech requests including caller PCM backpressure,
not just model inference. A request that arrives during release waits for the same native slot and
then opens the model normally. The ORT environment, persistent phoneme assets, document position,
and pinned audio resume clip remain intact. New Android versions may no longer supply these
legacy memory callbacks; the app does not manufacture replacement pressure events.

The optional SaT classifier has separate memory-pressure and recognition-triggered reclamation.
It uses the same native scheduler so a session cannot close during a classifier call. Neither optional
SaT nor the speech recognizer introduces a second resident TTS model.

A separate device benchmark reports observed process PSS (KiB) before synthesis, warmed, after
an idle model release, and after reactivation; it also reports cold, warm and reactivated first
non-silent PCM and total synthesis timing. Run against an installed instrumentation APK:

```sh
adb shell am instrument -w -e class \
  org.beuke.localreader.TtsBenchmarkTest#benchmarkIdleMemoryAndReactivation \
  -e benchmarkIdleMemory true \
  org.beuke.localreader.preview.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s LorevelinBenchmark:I '*:S'
```

Record `IDLE_RESULT` on representative Android devices. PSS includes the entire process and native
allocators may retain freed pages; the close operation does not guarantee an immediate PSS drop.
Do not infer a production idle interval from these tests without representative physical-device
data and a playback-continuity check.
