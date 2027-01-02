# Architecture and component map

`LorevelinApp` creates process-owned collaborators lazily. The activity renders their state; it is neither the owner of the audio player nor a durable job scheduler. Most code is in [one Kotlin package](../native-app/src/main/kotlin/org/beuke/localreader/); [the JNI bridge](../native-app/src/main/cpp/phonemizer.cpp) is a narrow exception for phonemization.

```mermaid
flowchart LR
    UI[ReaderActivity] --> IM[ImportManager]
    IM --> Parsers[ArticleImporter / BookImporter]
    IM --> Store[LibraryStore]
    UI -->|MediaController| Service[ReadingService]
    UI --> EM[ExportManager]
    UI --> Follow[ReaderFollowUi / ReaderFollowScroll]
    UI --> Draft[ReaderImportDraft]
    UI -->|separate activity| STT[TranscriptionActivity]
    STT --> ASR[OfflineAsr / Sherpa / VAD]
    STT -->|explicit Save| IM
    Platform[SystemTtsService / Selection / Voice preview] --> Engine
    EM -->|unique work| EW[ExportWorker]
    Service --> Store
    EW --> Store
    Service --> Clips[ResumeClipStore]
    Service --> Plan[ReadingPlan]
    EW --> Plan
    Service --> Engine[NanoEngine]
    EW --> Engine
    Plan -->|optional| Sat[SatBoundaryEngine]
    Engine --> Scheduler[SynthesisScheduler]
    Sat --> Scheduler
    Scheduler --> Native[eSpeak JNI / ONNX Runtime]
    Engine --> WAV[WavWriter]
```

## State ownership

`LorevelinApp` is the manual dependency container and process supervisor for the library, importer, export observer and speech engine. `ReadingService` alone owns ExoPlayer and its playlist. The reader connects through a composition-owned MediaController; screens observe read-only `StateFlow` snapshots using lifecycle-aware collection. A plain Compose state holder retains the small reader-follow state and a separate immutable import draft owns correlated inputs. Dialog fields with potentially large or private text intentionally are not stored in a saved-instance Bundle.

Transcription has foreground jobs with bounded waveform and transcript preview; raw microphone PCM is not persisted. Only explicit Save flows through ImportManager to LibraryStore. System TTS, text selection, voice preview, reader and export use the shared Nano/Mini engine and synthesis scheduler. Optional SaT shares ONNX Runtime and the native permit but has its own tokenizer/session. No WebView is involved.

**Where a rule belongs.** A change to what counts as a segment, a progress boundary or a valid PCM window should be testable with text, numbers or arrays on the JVM. A change to *when* to commit an index, cancel a fill job or release a tensor belongs with the resource owner. For example, `pcmWindow` calculates indices, `fadeEdges` modifies an owned copy, and `NanoEngine` scopes native results to a single forward pass. The library index and Android callbacks intentionally remain imperative: ordering their effects is part of correctness.

**Where to start debugging.** Wrong highlighted paragraph: start with `ReadingPlan`, the snapshot index/generation/mode and `ReaderFollowScroll`'s measured text-line range. Manual browsing is independent of playback position. Wrong voice after reopening: compare `Article.voice`, `Voice.resolve` and the resume clip match. Audio file exists but the UI never offers Save: inspect `ExportWorker` completion and `ExportManager`'s observation of unique work, not the reading plan.

See [quality audit](QUALITY-AUDIT.md), [domain contracts](DOMAIN_MODEL.md), [state and recovery](DATA_FLOW.md), [design decisions](adr/README.md) and the [guide index](README.md).
