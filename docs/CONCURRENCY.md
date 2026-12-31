# Concurrency, resource ownership and performance

| Owner | Lifetime | Serialization or bound |
|---|---|---|
| `ReaderActivity` | Composition / activity | Lifecycle-aware state collection; releases its controller future on disposal. A `LaunchedEffect` keyed by article ID loads the selected plan. The visible text window is at most 100 segments; the plan itself covers the whole document. |
| `LorevelinApp` | Process | Main application scope with a supervisor job. Import progress and export presentation can outlive a screen. The store moves file work to IO and guards reads and commits with its instance mutex. |
| `ReadingService` | Media service | Main-thread player access. Command and checkpoint mutexes serialize separate operations. A single fill job buffers current/future segments; reset cancels and joins it before releasing files. |
| `NanoEngine` | Shared by export and playback | One engine mutex covers preparation and inference. Only one language session and current speaker embedding are retained. Cancellation is checked between native calls, not promised inside them. |
| `ExportWorker` | WorkManager execution attempt | Owns a writer and checkpoint. The checkpoint is advanced only after syncing PCM. Storage and sync latency are part of export cost. |

`ReadingPlan` spends O(number of segments) space on offsets to make progress lookup O(1) and seek O(log n). Model inference and PDF OCR have different memory profiles: inference copies bounded waveform and duration buffers; OCR renders one page at a time with a four-million-pixel budget. Neither bound is a ceiling on process RSS or native allocations.

When investigating jank, distinguish a cold model load from UI frame latency. The emulator job samples PSS and exercises cold resumption; these are not frame benchmarks. Measure on the target device before trading readability for an optimization. See [verification](DEVELOPMENT.md), [state transitions](DATA_FLOW.md) and [index](README.md).

## Service-owned playback preferences and platform speech

Playback speed is a locally persisted preference applied by Media3; it does not change the stored character-progress fraction or the normal-speed audio export. A service-owned monotonic deadline pauses playback for the sleep timer even when the visible activity closes, while service/process lifetime limits still apply. The UI observes an immutable rate/countdown state. System TTS range callbacks identify original UTF-16 offsets; the shared synthesis scheduler gives interactive requests bounded priority between native model parts without opening a second resident model. The output path releases the native permit before waiting on platform PCM backpressure. A cancelled request discards queued audio, and normal reader/export requests cannot be permanently starved by platform speech. One native call itself is not necessarily interruptible until it returns.
