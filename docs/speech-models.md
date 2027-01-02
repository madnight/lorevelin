# Bundled Kitten speech models

Lorevelin 0.0.16 bundles two Apache-2.0 models, with no voice-model downloads or remote speech service:

| Engine | INT4 graph | Voice combinations | Default |
| --- | --- | ---: | --- |
| Kitten TTS 2 Nano | Separate 17M-parameter graph per language | 37 | Yes |
| Kitten TTS 2 Mini | One 82M-parameter multilingual graph | 88 | Optional |

Both support the app's eight languages: English, German, Spanish, Italian, Brazilian Portuguese, Russian, Hindi and French. The upstream Mini model supports additional languages, but Lorevelin does not currently bundle their voice packs or frontend data. The Mini graph and all eight voice packs add 93,467,312 bytes of raw assets. See the [third-party notice](../nano/LICENSE-NOTICE.md) and [asset lock](../nano/assets-lock.json) for exact graph, pack and vocabulary revisions and checksums.

## Selecting a model

Open Library > Settings, then select Kitten Nano or Kitten Mini under Speech model. The selection is persisted locally and defaults to Nano for existing installations. Changing it pauses playback and saves the document position; Play continues with the new model. Each model retains its own language defaults and article-specific selected voices. For an older article without a Mini voice, a matching named speaker in the prior voice's language is preferred; otherwise the first available speaker in that language is selected. Article text, progress, completion and favorites are independent of the model.

Mini is intended for experimentation with a larger speech network. It uses more memory and can synthesize more slowly than Nano. Real-time results from a cloud CPU or an Android emulator do not establish real-time or sustained playback on a physical phone.

## Rendering and lifecycle

Each synthesis request carries an immutable `Voice` containing a `SpeechModel`. The same native scheduler serializes both families. The old TTS graph is closed before a new one is opened. Switching Mini languages reuses its shared graph and changes only the voice embedding. Staged graph and voice assets have per-model, revision-scoped cache directories. The voice vocabularies retain separate token maps. The eSpeak frontend, sampling rate, PCM output path and ONNX Runtime remain shared.

An export captures its model, revision, voice, pauses and segmentation settings at enqueue time. Updating Settings does not change it. Recoverable export checkpoints match the same configuration before appending, preventing mixed-model WAV data. Old requests without model metadata use Nano; unverifiable old partial checkpoints restart rather than append. A resume clip matches model-specific voice and revision as well as document segment and rendering inputs. A model change does not rewrite the saved reading position.

External Android TTS requests using a named voice keep that voice and model, while language-only requests use the preferred model. Voice previews and selection playback use the same local scheduler. No new dependency or separate model runtime is required.
