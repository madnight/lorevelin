# Kitten Nano distribution and corresponding source

Lorevelin's own source in this repository is MIT-licensed. The app builds and distributes third-party components under their respective licenses; it is **not an entirely MIT-only binary**. The combined multilingual distribution includes GPL-3.0-or-later eSpeak code and is made available under GPL-3.0-or-later distribution terms, without restricting the MIT grant for the original application files.

- Kitten TTS 2 Nano model (including voice packs and English G2P): Apache-2.0. Exact revision [0843ae6](https://huggingface.co/KittenML/kitten-tts-2-nano/tree/0843ae614780b04e4260c91b601e374c4b81250d).
- Kitten SDK: Apache-2.0. Exact source [720189f](https://github.com/KittenML/KittenTTS-react-native/tree/720189f706e03cfcb78e19c37a89051c6243e01c). The Lorevelin adapter uses the SDK's on-device synthesis API with a bundled-file store, not its remote download/audio helpers.
- Separate eSpeak integration: GPL-3.0-or-later. Exact [wrapper source](https://github.com/dewana-sl/kittentts-espeak-ng/tree/4ad7176b97118af857d1140bd9a5910dd61796d6) and [eSpeak NG 1.52.0 source](https://github.com/espeak-ng/espeak-ng/tree/4870adfa25b1a32b4361592f1be8a40337c58d6c). The eSpeak wrapper is compiled to JavaScript using Emscripten 4.0.19. Standard GPL permissions to study, modify and redistribute this component apply.
- [Text-data source and attribution](https://huggingface.co/dewan-sl/kitten-tts-2-text/tree/aa463ca42e6346689c2193c57646aaa5530b5640) includes misaki/spaCy/CMUdict and eSpeak data under its stated licenses.
- ONNX Runtime Web 1.26.0 (MIT), pako 2.1.0 (MIT and zlib notices), other licenses are in `licenses/`.

The exact model/data and runtime files are recorded in `assets-lock.json` and `ort-lock.json`. Build without mobile-time downloads via `python3 nano/prepare.py` and `./build.sh`. The generated runtime modules in `runtime/` can be regenerated from the complete upstream source with `nano/rebuild-runtime.sh` (the script pins all source revisions and makes two explicit SDK modifications to require local-only assets and delegate playback to Lorevelin).

For recipients of an APK, the corresponding application source, original build scripts, pinned upstream GPL source, and runtime regeneration instructions are provided without charge. The sources are downloadable directly from the immutable links; `rebuild-runtime.sh` obtains and builds them. No proprietary TTS API or remote speech processing is used.
