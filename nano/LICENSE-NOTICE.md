# Native Kitten Nano and Mini distribution and corresponding source

Lorevelin's own application source is MIT. The combined multilingual APK includes
GPL-3.0-or-later eSpeak NG code and is made available under GPL-3.0-or-later
distribution terms, without restricting the MIT grant for the original app files.

- [Kitten Nano model and voice packs](https://huggingface.co/KittenML/kitten-tts-2-nano/tree/0843ae614780b04e4260c91b601e374c4b81250d):
  Apache-2.0; each actual archive is pinned by SHA-256 in `assets-lock.json`.
- [Kitten Mini model and voice packs](https://huggingface.co/KittenML/kitten-tts-2-mini/tree/8e89ae2a718ee4bb893c67d67657e520e6112faf):
  Apache-2.0; the official INT4 graph, eight language voice archives, vocabulary and configuration
  are pinned by SHA-256 in `assets-lock.json`. The bundled Apache-2.0 license text is in
  `licenses/SDK-APACHE-2.0.txt`. Mini uses the same local eSpeak NG front end as Nano.
- [Kitten SDK](https://github.com/KittenML/KittenTTS-react-native/tree/720189f706e03cfcb78e19c37a89051c6243e01c):
  Apache-2.0 source for the tokenization, phoneme folding, NPZ voice-pack format and trimming logic ported into Kotlin. No JS SDK is bundled.
- [eSpeak NG 1.52.0 source](https://github.com/espeak-ng/espeak-ng/tree/4870adfa25b1a32b4361592f1be8a40337c58d6c):
  GPL-3.0-or-later. The complete upstream source is obtained and verified using
  `scripts/prepare-kotlin-assets.py`; the small JNI wrapper, CMake files and build
  script are included here. All native phoneme libraries can be rebuilt with NDK r27c.
- [Text data](https://huggingface.co/dewan-sl/kitten-tts-2-text/tree/aa463ca42e6346689c2193c57646aaa5530b5640):
  pinned eSpeak data and notices.
- [ONNX Runtime](https://github.com/microsoft/onnxruntime/tree/v1.26.0): MIT; APK dependency pinned at 1.26.0.
- [PDFBox Android](https://github.com/TomRoush/PdfBox-Android/tree/2.0.27.0): Apache-2.0.
- [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android/tree/4.9.0): Apache-2.0.
  English/German tessdata-best-integer derivatives are pinned in the asset preparation
  script with both npm archive integrity and SHA-256 of the trained data archive.
- Jsoup MIT, OkHttp Apache-2.0, Kotlin/AndroidX Apache-2.0.

The full corresponding application source, build scripts, pinned upstream GPL
source and configuration are freely available. The preview does not contact a
speech/OCR service, download a voice model at runtime, or include WebView code.
