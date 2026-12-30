# Lorevelin

**Private, offline multilingual text-to-speech for Android.**

Lorevelin turns pasted text and web articles into spoken audio. It extracts the readable content of a page, keeps your articles in a local library, and remembers where you stopped listening. Speech synthesis runs entirely on the device using Mesmer Heart v3 (English) and Kitten TTS 2 Nano, without accounts, cloud TTS services, subscriptions, or WebGPU. Nano supplies 37 voices across eight languages; the Android app uses native ONNX Runtime CPU inference, with a local WASM backend in browser tests.

[![Android CI](https://github.com/madnight/lorevelin/actions/workflows/android.yml/badge.svg)](https://github.com/madnight/lorevelin/actions/workflows/android.yml)

**Download:** [latest published APK release](https://github.com/madnight/lorevelin/releases/latest). Main is the development branch and may include features not yet released.

## Screenshots

<p align="center">
  <img src="docs/screenshots/library.png" alt="Lorevelin library with saved articles and reading status" width="300">
  <img src="docs/screenshots/playback.png" alt="Lorevelin article reader with highlighted text and playback progress" width="300">
</p>

The screenshots show the actual responsive app interface rendered in Firefox at a phone-sized viewport with sample articles. They are not Android-device screenshots.

## Features

- **Article import:** enter a public HTTPS URL, or share a link from another Android app.
- **Wikipedia extraction:** removes navigation, citation markers, edit links, infoboxes, tables, references, bibliographies, and other page clutter before narration.
- **Book import:** choose a local PDF or EPUB with Android's file picker. EPUB spine order is preserved; PDF embedded text is preferred and local English/German OCR is used for scanned pages.
- **Pasted text:** save up to two million characters with an optional title, or share text from another app.
- **Local library:** keep multiple articles; filter all, in-progress, or completed items; long-press or right-click an article to delete it with confirmation, or reset entries.
- **Player:** stream short segments incrementally, play, pause, resume, navigate between sentences, tap text to move to a particular sentence, and seek with the progress slider. Select any supported Nano voice in the reader.
- **Estimated listening time:** see the total in the library and estimated elapsed / total time alongside the player percentage. Estimates use 150 words per minute for English (also the fallback) and 135 for German; actual narration varies by voice and text.
- **Persistent progress:** saves the current text segment and fractional position, including after closing and reopening the app. Percentage is estimated from text lengths and position within a segment.
- **Offline audio export:** generate an article or book as a WAV in the background with progress and cancellation, then choose a destination with Android Save As. Audio is written in bounded blocks, not accumulated in RAM.
- **Offline narration:** the voice model, phonemizer, and WebAssembly runtime are bundled in the app. No speech-generation API or model download is needed.
- **Responsive interface:** supports light and dark system themes and highlights the current segment.

## Getting started

1. Download the signed APK from [Releases](https://github.com/madnight/lorevelin/releases), or build it using the steps below, and install it on Android.
2. Select **Add** and choose **Article URL** or **Paste text**.
3. For an article URL, use an English Wikipedia page or another publicly accessible HTTPS article.
4. Save the article and select **Listen**. Pause or seek whenever necessary.
5. Return to your library and reopen the same article to resume. Mark it complete when finished.

A connection is needed only to retrieve web articles, not to import local PDF/EPUB files or synthesize speech. Once imported, their text and all voice models are available offline.

## Requirements

- Android 8.0 (API 26) or later, 64-bit ARM or x86_64; targets Android 15 (API 35).
- An up-to-date Android System WebView with WebAssembly SIMD and Web Audio support. API 26 alone does not establish that an older WebView can run the engine.
- Nano supports English, German, Spanish, Italian, Brazilian Portuguese, Russian, Hindi and French, with 37 language-specific voices. Automatic mode uses article language metadata or a best-effort local heuristic for pasted text; select a voice to override it. Mesmer remains the default English voice.

## Build from source

The small app uses Java and Android SDK command-line tools rather than Gradle. The build downloads pinned Eclipse ECJ and Jsoup jars from Maven Central if they are not already provided. The original Mesmer bundle is checked in; Nano and ORT assets are staged at build time from immutable SHA-256-locked sources in `nano/`. The APK then contains all eight model packs and language data, with no first-use model download.

Install JDK 21, Python 3, Node.js/npm, Bash, curl, and Android SDK command-line tools. Then:

```sh
sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools"
export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
git clone https://github.com/madnight/lorevelin.git
cd lorevelin
./build.sh
adb install -r dist/Lorevelin.apk
```

Set `ANDROID_SDK_ROOT` to your actual SDK location. The output is `dist/Lorevelin.apk`, signed with a local development key by default. To use an existing signing key, supply `LOREVELIN_KEYSTORE`, `LOREVELIN_KEYSTORE_PASSWORD`, and optionally `LOREVELIN_KEY_ALIAS` and `LOREVELIN_KEY_PASSWORD` through your environment. Keep all private signing material outside Git. Existing installs require the original signer for an in-place update. The package ID remains `org.beuke.localreader` for compatibility with the earlier Local Reader prototype.

Optional environment variables: `ANDROID_BUILD_TOOLS`, `ECJ_JAR`, and `JSOUP_JAR` override the default tools or dependencies.

## Architecture

| Component | Purpose |
| --- | --- |
| `src/org/beuke/localreader/MainActivity.java` | Native Android WebView host, share intent, local atomic file storage, HTTPS import bridge |
| `src/org/beuke/localreader/ArticleExtractor.java` | Jsoup HTML parsing, Wikipedia-specific cleanup and general article extraction |
| `assets/index.html`, `style.css`, `app.mjs` | Library and reader interface, playback and persistence |
| `assets/model.mjs` | Sentence segmentation, progress calculation and seeking |
| `assets/tts-worker.mjs` | Asynchronous CPU speech synthesis |
| `assets/mesmer-heart-v3/` | Bundled Mesmer Heart v3 model, WASM runtime and phonemizer |
| `tests/` | Extraction and browser-based playback regressions |

The native app retrieves HTML and extracts text; it does not display arbitrary external web pages. The local interface uses an isolated synthetic HTTPS origin. A Web Worker progressively requests bounded chunks of 24 kHz PCM; the Android native CPU ONNX bridge runs Nano inference and serves only private, short-lived output tokens. Web Audio schedules playback. Audio export writes PCM16 incrementally to private cache, finalizes a WAV header, then streams the file through Android's Storage Access Framework.

## Privacy and limitations

- No account, advertisements, analytics, cloud speech API, or storage synchronization. Articles and progress are stored in the application's private storage; system backup is disabled.
- The app has Internet permission for user-initiated URL imports; local books, OCR, voice and export do not require Internet access. The requested website can see connection metadata, as with any ordinary browser request.
- URL imports use public HTTPS, bounded response size and redirect count, and reject obvious private-network addresses. Imported HTML is reduced to text rather than executed.
- Some sites require JavaScript, authentication, or subscriptions. Lorevelin does not bypass those requirements. Extraction is heuristic; tables, equations and figures may be skipped.
- Screen-off playback and foreground services are not implemented. Full-article export runs asynchronously while the app remains open, not as a guaranteed OS-background service. The UI renders a bounded text window, segments are limited, and playback and export do not run two speech engines concurrently.
- The WAV format has a roughly 4 GiB file limit; enough free space is required for the temporary and saved copies. Input text is capped at two million characters and the library has an aggregate storage limit.
- Uninstalling the app removes the local library. Preserve the signer for upgrades.

## Testing

The APK build and v2/v3 signature checks have passed. Extraction was tested with an automated HTML fixture and downloaded English Wikipedia HTML (General relativity, about 62,000 characters extracted). The responsive UI was tested in Firefox with actual WASM inference and non-silent PCM, a simulated audio-output clock, and assertions for saving, pause/resume, next segment, completion, reopening, multiple articles and deletion. The browser test uses a simulated output clock. An Android 15 emulator instrumentation job exercises the real native WebView, offline playback and progress, Activity recreation, seeking, completion, filters, native URL validation, long-press deletion, Nano inference, WAV export a bounded long reader window, native file-picker request/response and local EPUB/PDF OCR with synthetic fixtures. The pipeline records sampled app and WebView memory. Physical audio-device playback and live web import should still be checked on the target device.

Run the fixture test after building:

```sh
mkdir -p dist/testclasses
javac -cp ".deps/jsoup-1.18.3.jar" -d dist/testclasses \
  src/org/beuke/localreader/ArticleExtractor.java tests/ExtractorTest.java tests/LiveFixture.java
java -cp "dist/testclasses:.deps/jsoup-1.18.3.jar" ExtractorTest
```

Run the JavaScript unit tests:

```sh
node --test tests/model.test.mjs
```

Run the browser regression:

```sh
python3 -m pip install playwright
python3 -m playwright install firefox
python3 tests/browser.py
```

The test writes screenshots into `dist/`. Set `CHROMIUM_EXECUTABLE` to a local Chromium executable to use Chromium instead. The native instrumentation test APK is built with `tests/android/build.sh` after a debug build; the CI emulator installs both APKs signed with the same temporary debug key and runs the test with `adb shell am instrument`. Emulator logs are uploaded separately.

## Importing local books

See [local PDF/EPUB import](docs/book-import.md) for the text-first OCR strategy, document limits, parser licenses and testing.

## Exporting audio

See [offline WAV export](docs/audio-export.md) for conversion, cancellation, Save As, storage requirements and tested memory limits.

## CI and release workflow

GitHub Actions builds and checks the APK on pushes to main and pull requests, runs Java and JavaScript unit tests, real CPU-WASM browser integration with all eight Nano languages, incremental WAV export and real local PDF/EPUB OCR tests, then executes Android emulator instrumentation against the same debug APK. It uploads debug/unsigned/test APKs, checksums, screenshots and native logs as workflow artifacts. Debug APKs use a temporary development key and are not the public release or a substitute for updates.

A versioned release on main has a matching `releases/vX.Y.Z.json` with the immutable staging commit, APK hash, and release certificate fingerprint, plus Markdown release notes. The private key remains offline. An authorized maintainer builds and signs the corresponding APK locally using the same key, stages only that publicly distributable APK on a separate release branch, and pins its commit in the release configuration. CI verifies the SHA-256, certificate, version and every APK payload entry against the independently compiled unsigned build before creating a GitHub Release. Both build and native-integration jobs must succeed before publishing future releases. Existing releases are never overwritten.

## License and dependencies

The original Lorevelin application code is licensed under the [MIT License](LICENSE). The multilingual binary contains additional Apache-2.0, MIT and GPL-3.0-or-later components. See [Nano licensing and corresponding source](nano/LICENSE-NOTICE.md), including exact upstream sources and regeneration instructions; a binary containing eSpeak is not MIT-only.

The bundled Mesmer Heart v3 runtime, model and phonemizer retain their Apache-2.0 license and upstream notices: [LICENSE](assets/mesmer-heart-v3/LICENSE), [NOTICE](assets/mesmer-heart-v3/NOTICE), [component attribution](assets/mesmer-heart-v3/LICENSES.md). See the [Mesmer TTS project](https://mesmer.tools/free-tools/tts-generator) for more information. The bundle corresponds to the CPU voice used in the original blog implementation, pinned at revision `40a3b2aa25ac9f1eea64b7ecb1da39891590820e`.

[Jsoup](https://jsoup.org/) 1.18.3 is MIT-licensed; see its [license](assets/jsoup-LICENSE.txt). Article content remains subject to its original copyright and licensing.
