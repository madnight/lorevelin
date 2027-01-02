# Concurrency, resource ownership and performance

| Owner | Lifetime | Serialization or bound |
|---|---|---|
| `ReaderActivity` | Composition / activity | Lifecycle-aware state collection; releases its controller future on disposal. A `LaunchedEffect` keyed by article ID and segmentation loads the selected plan. Follow uses the live index/generation/mode and real paragraph layout; disposal cancels effects. The visible text window is at most 100 segments; the plan itself covers the whole document. |
| `LorevelinApp` | Process | Main application scope with a supervisor job. Import progress and export presentation can outlive a screen. The store moves file work to IO and guards reads and commits with its instance mutex. |
| `ReadingService` | Media service | Main-thread player access. Command and checkpoint mutexes serialize separate operations. A single fill job buffers current/future segments; reset cancels and joins it before releasing files. |
| `SynthesisScheduler` / `NanoEngine` | Process | One native permit for phonemizer, inference or classifier-window work, with request-wide activity leases for idle release. Only one Nano or Mini TTS session and current speaker embedding are retained. Cancellation is checked between native calls, not promised inside them. |
| `SatBoundaryEngine` | Process, optional | Same native permit and ORT environment; separate optional session/tokenizer. Memory-pressure reclamation is deferred to a safe permit. |
| `TranscriptionActivity` | Foreground activity | Process-wide admission flag prevents concurrent recognition across activity recreation; cancels capture on stop and releases native resources and admission in `finally`. |
| `ExportWorker` | WorkManager execution attempt | Owns a writer and checkpoint. The checkpoint is advanced only after syncing PCM. Storage and sync latency are part of export cost. |

`ReadingPlan` spends O(number of segments) space on offsets to make progress lookup O(1) and seek O(log n). Model inference and PDF OCR have different memory profiles: inference copies bounded waveform and duration buffers; OCR renders one page at a time with a four-million-pixel budget. Neither bound is a ceiling on process RSS or native allocations.

Native scheduling limits interactive priority: at most two consecutive interactive grants when normal work is waiting. The permit is released between native calls and before output backpressure. A whole-request activity lease prevents idle reclamation while a request still owns work; cancellation releases a grant or removes a queued ticket. Model switching closes the previous TTS graph session before loading another. The Mini graph is shared across languages; Nano has separate language graphs.

SaT is lazy and samples memory at intervals during classification. It requires at least 512 MiB available and pre-load PSS below 1,250,000 KiB, and declines to continue above 1,800,000 KiB after load. These guards are not a hard memory ceiling. Recognition proactively frees the optional classifier before loading recognizer/VAD models; it shares the bundled ONNX Runtime rather than loading another runtime package.

When investigating jank, distinguish a cold model load from UI frame latency. The emulator job samples PSS and exercises cold resumption; these are not frame benchmarks. Measure on the target device before trading readability for an optimization. See [verification](DEVELOPMENT.md), [state transitions](DATA_FLOW.md) and [index](README.md).

## Service-owned playback preferences and platform speech

Playback speed is a locally persisted preference applied by Media3; it does not change the stored character-progress fraction or the normal-speed audio export. A service-owned monotonic deadline pauses playback for the sleep timer even when the visible activity closes, while service/process lifetime limits still apply. The UI observes an immutable rate/countdown state. System TTS range callbacks identify original UTF-16 offsets; the shared synthesis scheduler gives interactive requests bounded priority between native model parts without opening a second resident model. The output path releases the native permit before waiting on platform PCM backpressure. A cancelled request discards queued audio, and normal reader/export requests cannot be permanently starved by platform speech. One native call itself is not necessarily interruptible until it returns.
