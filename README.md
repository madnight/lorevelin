# Lorevelin

**Private, offline multilingual text-to-speech for Android.**

Lorevelin imports readable content from articles, pasted text, EPUB and PDF documents,
organizes a local library, generates speech offline and remembers the listening position.
The native Kotlin migration uses Jetpack Compose, Android Media3 and Kitten TTS 2 (Nano and Mini).
A small native C++ adapter to eSpeak NG supplies phonemes to ONNX Runtime.

[![Native Android CI](https://github.com/madnight/lorevelin/actions/workflows/android-kotlin.yml/badge.svg)](https://github.com/madnight/lorevelin/actions/workflows/android-kotlin.yml)

**Download:** [latest published stable APK](https://github.com/madnight/lorevelin/releases/latest).
Release APKs use the production package ID `org.beuke.localreader`. The development preview uses a separate package ID to coexist with existing installations. Version 0.0.4 adopts a new production signing certificate; older installations signed with a different certificate cannot be upgraded in place.

Lorevelin can also act as an [Android system text-to-speech engine](docs/system-tts.md) for other applications, using its local voices.

### Optional neural sentence detection

Settings → **Neural sentence detection (optional)** enables a local SaT-3L-SM model with packed 4-bit embeddings. It classifies punctuation boundaries within overlapping, bounded text windows before speaking each reading block. One block is prepared at a time; the existing synthesis queue controls prefetch. The old ICU plan is the default, and ICU also serves as a fallback if the model cannot load or memory is insufficient. New reader sessions and exports use the setting; Android system TTS is unchanged. Normalized saved progress remains compatible because both modes share canonical character weights. The optional model is bundled offline, increasing APK size but requiring no model downloads or network access at runtime.

[Host model comparison, measurements and reproduction](docs/sentence-model-benchmark.md).

## Features
- Import public HTTPS webpages with article and Wikipedia backmatter cleanup.
- Search Wikipedia directly from the library or Add menu: select a language edition, type at least
  three characters, and choose one of the top three live article-title suggestions to import.
- Import pasted text and local EPUB, PDF, TXT, HTML, and Markdown documents. PDF extraction
  reconstructs reading order, columns, and page margins; local English/German OCR handles scans.
- Chapter and PDF-page navigation, with a disk-backed index for document playback and export.
- Android Share/Open With and literal read-aloud from compatible text-selection menus.
- A local library with reading progress, completion, estimated total and elapsed listening times, favorites (pinned first and filterable), and a long-press or ⋮ article menu. Mark an unfinished article as completed directly in the library without opening it.
- Offline Kitten TTS 2 Nano (37 language/voice combinations) and Mini INT4 (88 language/voice combinations) in English, German, Spanish, Italian, Brazilian Portuguese, Russian, Hindi and French. Nano is the default; choose Mini in Library > Settings to try the larger model. Both models and all eight voice packs are bundled offline, without model downloads. Mini adds approximately 93.5 MB (89.1 MiB) of raw model assets and can require substantially more memory and synthesis time; real-time performance depends on the device. See [model selection and compatibility](docs/speech-models.md).
- Native streaming playback with a foreground Android media session, progress checkpoints, media controls, audio focus and playback resumption.
- The reader follows the actual active passage, including across long-document pages. Scrolling text or changing its page detaches follow without changing listening progress; Play/Resume reattaches. ICU highlights a sentence chunk, while optional SaT highlights its active bounded audio block.
- Adjustable playback speed, service-owned sleep timer, multilingual speech normalization and configurable short, normal or long punctuation pauses. German calendar dates (e.g. 6. Dezember), numeric dates, common ordinal expressions, abbreviations and multi-initial names remain intact instead of creating false sentence pauses.
- Offline speech-to-text in the separate **Transcribe** tab: local microphone recording with a live input waveform, audio-file transcription, explicit clipboard copy and saving into the reader library.
- Incremental, checkpointed foreground WAV export with progress, cancel and Android Save As.
- Android system light/dark theme, bounded reader text window and a user-controlled battery-settings link.

## Build the native Kotlin app
Start with the [contributor guide and architecture map](docs/README.md) for state ownership, data flow, design decisions and testing.

See [architecture, build and verification details](docs/native-kotlin.md).
Native source is in `native-app/src/main/kotlin`. The app uses a pinned Gradle wrapper.
The small JNI bridge and its corresponding upstream eSpeak source are built by
`scripts/build-kotlin-espeak.sh` and `scripts/prepare-kotlin-assets.py`.

Install JDK 21, Android SDK 35, build-tools 35, NDK r27c, CMake, Ninja,
Python and curl:
```sh
export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
python3 scripts/prepare-kotlin-assets.py
bash scripts/build-kotlin-espeak.sh
./gradlew --no-daemon :native-app:testDebugUnitTest :native-app:assembleDebug
adb install -r native-app/build/outputs/apk/debug/native-app-debug.apk
```

Android 8 or later on a 64-bit ARM / x86_64 device is supported by the native app manifest;
installed-app verification runs on Android 15. Physical-device validation is still required.
English in the native version uses Kitten TTS 2/eSpeak instead of the original Mesmer frontend.
No remote TTS, OCR, transcription or model-download service is needed.

## Native Android interface

<p align="center">
  <img src="docs/screenshots/library.png" alt="Native Lorevelin library interface" width="300">
  <img src="docs/screenshots/playback.png" alt="Native Lorevelin reader interface" width="300">
</p>

Screenshots from the Android 15 emulator integration tests of the native Jetpack Compose interface.

## Privacy and reliability
- Article URLs and live Wikipedia queries are explicit user requests; the query goes only to the
  selected Wikipedia edition and is not saved by Lorevelin. No analytics, accounts, remote inference or synchronization.
- The selected file is copied into bounded private temporary storage. Imported document bodies and
  page/chapter boundaries are recorded on disk; playback and export use a temporary segment index
  with bounded per-section processing. The existing document input limits remain in place.
- Text selection is read transiently without creating a library entry or fetching a selected URL.
- One active TTS graph and bounded audio segments keep long-document memory usage manageable. Idle model sessions can be reclaimed under memory pressure without disturbing active speech or the resume clip; see [idle model lifecycle](docs/idle-voice-memory.md).
- Playback runs independently of the visible activity. Android/OEM battery restrictions or force-stop can still interrupt playback; persisted progress provides recovery.
- Preview installs coexist with older production APKs. In-place upgrades require the same package and signing certificate. Preserve important content before removing an older installation. Preview and production libraries are separate.

## Tests
The native CI builds the app and instrumentation package, runs JVM regressions,
verifies APK signatures and 16 KiB ELF alignment, then runs installed-app offline
tests for actual Nano and Mini PCM, import/OCR, storage migration, Compose UI, media controls and resumption.
The system TTS engine prioritizes interactive platform requests at native part boundaries,
without loading a second resident model, and reports original UTF-16 text ranges to clients. System speech-rate and pitch requests are independent; Media3 Sonic processes non-neutral pitch in bounded PCM buffers.
The [real-document regression suite](docs/document-test-fixtures.md) exercises three EPUBs and three PDFs (including full Moby-Dick editions and a versioned arXiv paper) in regular Android CI.

The [sentence segmentation benchmark](docs/sentence-segmentation-benchmark.md) compares ICU, OpenNLP, and Lorevelin’s existing rules on manually labeled German and English Wikipedia text and punctuation stress cases. The [benchmark and corpus](bench/sentence-segmentation/) run only on demand in GitHub Actions, independently of regular Android CI.
CI also exercises local voice previews, favorites persistence, pause pacing, pitch and model reactivation. It records idle/released/reactivated PSS and first-PCM latency. A 10-minute idle soak can be requested with workflow dispatch or a pull request title containing [idle-soak]. Select 60 minutes in workflow dispatch for a longer manual soak. Physical Bluetooth output and OEM battery policies remain target-device checks.
The [pre-migration source and CI](https://github.com/madnight/lorevelin/tree/a25b71e52e10167a31d3f94c0329330354a581fd)
remain available in Git history.

## Android TTS benchmark

Run **[Android TTS benchmark](https://github.com/madnight/lorevelin/actions/workflows/tts-benchmark.yml)** with **Run workflow** in GitHub Actions. Choose 3, 5 or 10 warm repetitions per language. The suite uses a disposable, offline Android 15 emulator and the actual native Nano engine. It starts a fresh app process and clears only the emulator's app data for each language, measures cold first-segment synthesis, and measures repeated warm synthesis of a fixed article passage in all eight languages. It samples whole-process PSS every 250 ms, including native allocations, and validates non-silent generated WAV audio. Results use actual generated audio duration, not a word-count estimate. The on-demand suite also records first generated non-silent PCM latency, Media3 startup and rebuffer/queue-starvation metrics, and sampled long-document process memory. These additional measurements are not acoustic speaker latency or hardware underrun counts.

The job summary and downloadable artifact contain the Markdown table, raw repetitions, device/host metadata and instrumentation logs. To reproduce the README snapshot from a downloaded artifact:

```sh
python3 scripts/render-tts-benchmark.py measurements.jsonl environment.json results.md --update-readme README.md
```

<!-- tts-benchmark:start -->
Measured 2026-12-30T14:51:35+00:00 on [GitHub Actions](https://github.com/madnight/lorevelin/actions/runs/52773435239), source `0cb90e5223fd`.
Android 15 (API 35, x86_64), 2 virtual CPU cores, 3072 MiB configured RAM, acceleration `on`. Host CPU: Intel(R) Xeon(R) 6975P-C. 3 warm repetitions per language.

| Language | Voice | Audio (s) | Warm real-time multiplier (median; min–max) | Cold first segment (ms) | Baseline PSS (MiB) | Peak PSS (MiB) |
| :-- | :-- | --: | --: | --: | --: | --: |
| English | Eleanor | 13.8 | 8.14× (4.67–8.38×) | 4769 | 111.0 | 228.9 |
| German | Anna | 13.7 | 9.04× (7.14–9.18×) | 1553 | 112.9 | 246.0 |
| Spanish | Sofia | 14.6 | 9.00× (8.02–9.20×) | 1552 | 112.8 | 244.0 |
| Italian | Francesca | 15.8 | 9.54× (9.38–9.81×) | 1494 | 113.1 | 247.8 |
| Portuguese (Brazil) | Juliana | 18.5 | 10.28× (9.65–10.40×) | 1694 | 112.0 | 265.2 |
| Russian | Olga | 14.4 | 9.32× (9.29–9.36×) | 1477 | 113.0 | 249.0 |
| Hindi | Priya | 15.3 | 9.25× (8.89–9.30×) | 1447 | 113.0 | 239.0 |
| French | Juliette | 14.4 | 9.72× (9.71–9.84×) | 1431 | 112.9 | 247.1 |

**Interpretation:** real-time multiplier = actual generated PCM seconds / wall-clock synthesis seconds, including phonemization, WAV writing and finalization. Above 1× is faster than real time. Cold latency measures synthesis of the first playable segment after clearing app data, including model and frontend staging; it does not measure speaker output or UI delay. Peak PSS is the maximum sampled whole instrumented app-process proportional set size (including native allocations), not a guaranteed maximum. Emulator results are host-dependent, not physical Android phone performance.
<!-- tts-benchmark:end -->

### Idle model reclamation

Measured on the Android 15 emulator at [PR #6 CI run 52970328502](https://github.com/madnight/lorevelin/actions/runs/52970328502) (source `df39cc6`). The benchmark renders a 4.55-second English voice sample and explicitly requests an idle model release, then renders the same sample again.

| Measurement | Result |
| :-- | --: |
| Baseline app PSS | 113.7 MiB |
| Warm model PSS | 232.8 MiB |
| After idle release | 167.4 MiB |
| Observed reduction | 65.4 MiB |
| Cold first PCM | 1.46 s |
| Warm first PCM | 0.39 s |
| Reactivated first PCM | 1.44 s |
| Peak sampled PSS during installed integration suite | 504.2 MiB |

The release is opportunistic under memory pressure when the engine is idle, not a timed unload. PSS and model latency depend on the allocator, emulator host and physical hardware. First PCM is generation latency, not acoustic latency.


## License
Original Lorevelin application code is MIT. Native eSpeak NG and its glue are distributed
with the GPL-3.0-or-later component; the combined multilingual build is not MIT-only.
Model and runtime licenses are recorded in [Kitten model notices](nano/LICENSE-NOTICE.md) and [STT notices](docs/third-party/STT-NOTICE.md). Adapted PDF layout code retains the [Kanti Voice Apache-2.0 notice](docs/third-party/kanti-NOTICE) and [license](docs/third-party/kanti-LICENSE).
All corresponding eSpeak sources and build scripts are pinned and freely available.

## Developer API documentation

Lorevelin uses [Dokka](https://kotlinlang.org/docs/dokka-introduction.html) to generate HTML from KDoc, including public, internal, protected and private Kotlin declarations. Generate and open the documentation locally:

```sh
./gradlew :native-app:dokkaGenerate
# Open native-app/build/docs/api/index.html in a browser.
```

The native Android CI uploads the browsable HTML as a `lorevelin-api-docs-<commit>` artifact on every successful build. The KDoc and source are the canonical documentation; generated files are not manually maintained.
