# VoxSherpa-inspired improvements

Goal: improve Lorevelin without adding engines, runtime model downloads, servers, or copied GPL code. Keep one shared ONNX Runtime, bounded offline audio, and robust reader resume.

- Voice audition: identical bundled Nano path as normal speech; one foreground transient session, original sample per language, without mutating article or default voice or library. No audition while narration, export, or capture is active. Cancel on voice switching, selection, dismissal, backgrounding and audio-focus loss. Test sample language/length, cancellation and persistence.
- System pitch: honor Android's pitch request independently from speech rate; use a maintained audio processor, preserve bounded streaming, cancellation, UTF-16 range and frame offsets, neutral-rate path. Test signal pitch, duration, and real Android TTS callbacks.
- Pacing: persistent short/normal/long, unchanged default, snapshotted for synthesis requests and exports; invalidate incompatible cached audio. Verify real output and configuration migration.
- Favorites: persist on stable document IDs and retain progress; toggle and clearly surface pinned articles. Verify persistence, filter/order and deletion.
- Reclamation: safely release truly idle model sessions on memory pressure, not on screen-off alone. Serialize release and acquisition. Measure memory and cold reactivation; retain checkpoints and media-key resume. Verify race and cancellation paths and long-idle resume in CI.

Run existing unit tests, Detekt, lint, APK native compatibility and 16 KiB verification, all installed-app tests, and an explicit idle-soak test before merge. Physical Bluetooth/audio remains a separate device check. No release without request.
