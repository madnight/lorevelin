# Module Lorevelin

Offline Android reader implemented in Kotlin, using Jetpack Compose, Media3, ONNX Runtime, and WorkManager. This API reference includes application implementation details, not only public declarations.

# Package org.beuke.localreader

- **UI:** ReaderActivity owns navigation and UI-only state; ReaderPanels and ExportStatus contain stateless Compose controls and bounded text presentation.
- **Library and import:** LibraryStore serializes index/body changes and checkpoints. ArticleImporter and BookImporter extract bounded text; ImportManager owns the asynchronous import lifecycle.
- **Playback and export:** ReadingService owns the Media3 player and bounded look-ahead audio queue. ResumeClipStore retains one validated audio segment across process death. ExportManager and ExportWorker coordinate persistent, incremental WAV conversion.
- **Inference:** NanoEngine serializes model access and writes bounded PCM through WavWriter. EspeakPhonemizer calls the small C++ JNI bridge (`native-app/src/main/cpp/phonemizer.cpp`), which serializes the native eSpeak frontend and validates input/output bounds.
- **State and algorithms:** ReaderModel defines immutable voices and reading plans; TextSegmentation and PcmWindow isolate testable transformations, and LegacyEntry represents a parsed, immutable migration record. Progress is represented by character-weighted segments rather than by a mutable audio buffer.

Persistent article metadata and playback state are read-only snapshots. Mutable state is confined to the owner of the media session, coroutine job, stream, or on-disk transaction.
