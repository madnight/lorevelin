# Architecture and component map

`LorevelinApp` creates process-owned collaborators lazily. The activity renders their state; it is neither the owner of the audio player nor a durable job scheduler. Most code is in [one Kotlin package](../native-app/src/main/kotlin/org/beuke/localreader/); [the JNI bridge](../native-app/src/main/cpp/phonemizer.cpp) is a narrow exception for phonemization.

```mermaid
flowchart LR
    UI[ReaderActivity] --> IM[ImportManager]
    IM --> Parsers[ArticleImporter / BookImporter]
    IM --> Store[LibraryStore]
    UI -->|MediaController| Service[ReadingService]
    UI --> EM[ExportManager]
    EM -->|unique work| EW[ExportWorker]
    Service --> Store
    EW --> Store
    Service --> Clips[ResumeClipStore]
    Service --> Plan[ReadingPlan]
    EW --> Plan
    Service --> Engine[NanoEngine]
    EW --> Engine
    Engine --> Native[eSpeak JNI / ONNX Runtime]
    Engine --> WAV[WavWriter]
```

**Where a rule belongs.** A change to what counts as a segment, a progress boundary or a valid PCM window should be testable with text, numbers or arrays on the JVM. A change to *when* to commit an index, cancel a fill job or release a tensor belongs with the resource owner. For example, `pcmWindow` calculates indices, `fadeEdges` modifies an owned copy, and `NanoEngine` scopes native results to a single forward pass. The library index and Android callbacks intentionally remain imperative: ordering their effects is part of correctness.

**Where to start debugging.** Wrong highlighted paragraph: start with `ReadingPlan` and the snapshot index. Wrong voice after reopening: compare `Article.voice`, `Voice.resolve` and the resume clip match. Audio file exists but the UI never offers Save: inspect `ExportWorker` completion and `ExportManager`'s observation of unique work, not the reading plan.

See [domain contracts](DOMAIN_MODEL.md), [state and recovery](DATA_FLOW.md), [design decisions](adr/README.md) and the [guide index](README.md).
