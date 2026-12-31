# Offline speech recognition

Lorevelin uses the pinned Sherpa-ONNX 1.13.4 Kotlin API, its JNI bridge, multilingual Whisper Tiny INT8, and Silero VAD. Both speech directions share one official ONNX Runtime Android 1.27.0 artifact. Build-time staging checks SHA-256 for every external file; the APK check verifies one runtime per ABI, exact native hashes and 16 KiB ELF alignment. The paired versions must agree: Android failed to load Sherpa 2.0.4 (requires VERS_1.28.2) with ORT 1.32.0 (exports VERS_1.32.0). Both JNI bridges now require VERS_1.27.0, checked on each APK with readelf. Update both dependencies together. No new runtime or model is downloaded while using the app. The recognizer model is approximately 103 MB on disk, not its RAM consumption.

## Use

Open the **Transcribe** tab next to Library. Choose Automatic language or an explicit language. Record speech to obtain completed utterances as the speech detector finds a pause or the maximum segment length. A bounded live microphone waveform shows input levels and stays flat in silence. Stop recording finishes any queued audio; Cancel retains already finalized text. Choose audio file uses Android's native codec support and processes the first audio track. The transcript is not stored unless Save to library is selected. Copy to clipboard copies the complete transcript, not merely the preview; Android's clipboard is separate from Lorevelin's private storage. No audio recording file is retained. Microphone permission is requested only when the user taps Record speech. Leaving the activity, screen-off, or audio-focus loss cancels capture rather than recording in the background. Existing reading is checkpointed and stopped first; resume manually from the library.

## Reliability boundaries

Capture runs through a bounded PCM queue, reporting an error rather than silently dropping audio on a device that cannot keep up. PCM resampling and file decode process bounded buffers; VAD produces utterance segments, not token-by-token native streaming. Recognition uses a single session per job and releases streams, VAD and recognizer in ownership order. Native inference itself is synchronous and may take one bounded segment to return after cancellation. Text is appended only after finalized inference, with a bounded preview and the existing library text cap. The audio duration cap is four hours; Android codec support varies by device. No speech data is logged or sent over the network. The automatic language option detects per speech segment, so an explicit language can improve short utterances.

## Verification

`AsrPcmTest` checks resampling phase and bounded output. `OfflineAsrTest` runs existing native Nano synthesis, actual Android audio decoding, resampling, VAD and Whisper for English and German; it checks recognizable keywords, silence handling, repeated session release, elapsed time and sampled process PSS. `TranscriptionScreenTest` verifies explicit foreground controls and language selection. These tests run with the normal Android offline integration suite. Physical microphone capture, acoustics, accuracy on diverse real-world speech and manufacturer-specific devices are separate checks. Test results are not promises of a hard maximum memory footprint or complete freedom from bugs.

The build artifacts and corresponding licenses are documented in [STT notices](third-party/STT-NOTICE.md).
