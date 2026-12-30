# 0001: Plain Kotlin boundaries for text and PCM rules

**Status:** Accepted in this refactor.

**Context and constraints.** Playback and export must agree on segmentation. Audio trimming depends on token durations, not on Android or the ONNX session lifetime. Existing saved progress and audible behavior must remain compatible. Avoid copying document-length lists or waveforms solely to achieve immutability.

**Decision.** Keep sentence iteration, bounded word packing and surrogate-safe token splitting separate from plan construction. Compute a validated half-open PCM window from numbers; fade the caller-owned waveform in place. Tensor creation, cleanup and WAV writes stay in the engine. Use ordinary functions and a small value type in the existing module.

**Alternatives and consequences.** Keeping these rules inline saves names but requires following native resource scopes to reason about sample bounds. A separate Gradle module or injected strategy for each rule would enforce a stronger boundary but adds build and wiring costs without a second implementation. The selected approach permits JVM tests and bounded working storage; package boundaries alone do not prevent future Android imports. Reconsider a separate module if a second platform consumes these rules or framework dependencies start entering the core.

See [PCM contract](../DOMAIN_MODEL.md), [tests](../DEVELOPMENT.md) and [decision index](README.md).
