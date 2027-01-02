# Lorevelin as an Android text-to-speech engine

Lorevelin registers Android's standard `TextToSpeechService`. Other applications
can select Lorevelin explicitly, or use the system preference.

1. Open Android Settings, search for **Text-to-speech output** (often under
   Accessibility or Languages & input).
2. Select **Lorevelin** as the preferred engine.
3. Open its engine settings to choose a default speaker for each language.
   Android apps can also choose any of 37 Nano and 88 Mini language/voice combinations via the standard Voice API.

The engine uses the bundled Kitten TTS 2 Nano and Mini INT4 models covering English, German,
Spanish, Italian, Brazilian Portuguese, Russian, Hindi and French. Android
speech-rate requests are mapped to the model's 0.5x to 2x range. Independent
pitch requests are applied by Media3 Sonic in the 0.5x to 2x range without changing the model's speech rate; neutral pitch leaves PCM bit-exact. Requests use the
same shared synthesis engine and native scheduler as article playback and export. Named voices
use independent `nano:language:name` and `mini:language:name` identifiers. Existing Nano IDs
remain valid; an explicitly named voice takes precedence over the globally preferred model.
Language-only requests use the selected model and its own per-language default.
Audio is sent as 24 kHz mono PCM16 in bounded buffers on Android's synthesis
thread; cancellation propagates to the native producer between inference calls.
External text is never added to the library, logged, saved or uploaded by the
TTS service. It does not force changes to the system preferences. Applications
with their own proprietary speech engines may ignore the Android TTS setting.

The Android instrumentation suite tests engine discovery, voice enumeration,
unsupported languages, and real offline speech synthesis through the public
TextToSpeech client, including valid non-silent WAV output.
