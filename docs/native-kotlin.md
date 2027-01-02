# Kotlin/Compose migration
The native module uses Kotlin 2.1, Jetpack Compose, Android Media3 and native ONNX Runtime. The Android app's code does not execute a WebView, JavaScript or WebAssembly. A minimal C++ JNI adapter is built from the pinned GPL eSpeak NG 1.52.0 source. The offline models are eight checksum-locked Kitten Nano INT4 language graphs and one shared Kitten Mini INT4 graph, with separate model-specific packs in all eight languages. Both use the native eSpeak frontend rather than the former web-only Mesmer/Misaki frontend; pronunciation and voice quality must be compared on the target device. See [model selection](speech-models.md).

## Architecture
- Bounded text segmentation and time estimates; UTF-16 surrogate pair boundaries preserved. The library stores bodies separately from an atomic metadata/position index. Previous library JSON is retained after migration; no silent clearing on parse errors.
- Structured application-scoped import jobs and a foreground WorkManager export job and a foreground `MediaSessionService` for playback. Media3/ExoPlayer owns media buttons, audio focus, local wake mode and noisy-device handling. The service checkpoints progress periodically and at changes, and reconstructs the last article/voice/position in `onPlaybackResumption` when the system has terminated its previous player. Only the application's own controller can issue custom reader commands.
- One active language session and one bounded synthesis call at a time; per-segment WAV files, bounded lookahead, and cleanup when segment files are no longer in the playlist. Export writes PCM incrementally to disk, not a document-length buffer. Each complete segment is synced and checkpointed atomically so rescheduled work can truncate a partial tail and resume. Android may still throttle background work, including foreground media-processing time limits. Book OCR renders one bounded page at a time.
- URL importer permits only public HTTPS URLs, validates resolved destination addresses and limits redirect count and response size. Local file picker gives access to only the selected book. No accounts, telemetry, runtime model downloads or cloud TTS/OCR.
- EPUB extraction follows the package spine; PDFBox first tries page text; local Tesseract English/German handles scanned pages.
- A user-controlled Android battery-settings link is provided. No global optimization exemption is requested and no wake lock is held indefinitely when paused.

## Building the preview
Install JDK 21, Android SDK 35, build-tools 35, NDK r27c, CMake, Ninja, Python and curl. Then:
```sh
export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
python3 scripts/prepare-kotlin-assets.py
bash scripts/build-kotlin-espeak.sh
./gradlew --no-daemon :native-app:testDebugUnitTest :native-app:assembleDebug :native-app:assembleDebugAndroidTest
```
The Gradle wrapper verifies its pinned distribution checksum. The generated APK has the **preview** application ID, `org.beuke.localreader.preview`, deliberately separate from production installations so both can coexist without touching production library data. The release variant preserves the production application ID and must be signed with the current production certificate (used since v0.0.4) for in-place upgrades; do not uninstall the existing app merely to try the preview.

## Verification and limits
Native Android tests cover real offline non-silent PCM in eight languages, library migration and checkpoint reconstruction, EPUB/PDF+OCR, Compose library UI, Media3 playback with the activity closed, media-key pause/resume and reconstructing a cleared media session. CI tests emulator audio state, not audible Bluetooth sound. In addition, the APK checks each native library for 16 KiB ELF segment alignment. Long-form input and disk caps do not prove a universal RAM ceiling; the emulator CI records sampled PSS. Test on a real arm64 Android device with screen locked for at least an hour, after Bluetooth disconnect/reconnect, during an incoming call and with manufacturer-specific battery restrictions. A user force-stop may prevent Android from resuming the app from external media controls until it is opened again. The foreground service and persisted position reduce lifecycle risk but cannot prevent all OEM process restrictions.

See [Android's Media3 background playback guide](https://developer.android.com/media/media3/session/background-playback), [coroutine best practices](https://developer.android.com/kotlin/coroutines/coroutines-best-practices), and [Doze and App Standby](https://developer.android.com/training/monitoring-device-state/doze-standby).

The service also keeps exactly one private current WAV segment, validated against the
article, voice, segment index, pacing and text digest, including neural-context identity for SaT. After an idle service/process restart,
the first buffered audio is available without waiting for a model cold load.
The media-button receiver declines to start a new playback service if no current
resume segment exists. A separate emulator test kills a background process without
force-stopping it and requests playback through Android's media-key route, while
the opt-in idle soak waits 10 real minutes by default (or 60 via manual dispatch) with the screen off. Neither is proof
of physical Bluetooth behavior on a specific phone.
