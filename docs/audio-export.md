# Offline audio export

Choose the desired voice, open an article, then tap **Download audio (WAV)**. The entire article is converted one text segment at a time; the progress bar reports completed segments. Listen playback stops before conversion so two synthesizers do not run at the same time. You can return to the library while conversion proceeds. Tap Cancel to stop and discard the temporary audio.

Once conversion finishes, choose **Save WAV** to open Android's system Save As dialog, select a destination and save the mono PCM16 WAV. Cancelling the system picker leaves the completed temporary file available so that you can try again. No shared-storage permission is needed; nothing is written to shared storage until you choose a destination. The source device's listening position is not modified by export.

Audio is produced on-device; the worker's current segment is quantized to PCM16 and appended in chunks of at most 128 KiB to a temporary file in the app's private cache. The WAV header is finalized only after all segments have succeeded. Save As copies the finalized file using a 64 KiB buffer. The implementation never holds the full book's PCM or output WAV in RAM. The export currently supports files up to the standard RIFF WAV limit (approximately 4 GiB) and requires sufficient device storage for the temporary copy plus the saved output.

This is an asynchronous, in-app job, not an Android foreground service. Keep the app open during conversion; the job is not guaranteed to continue if Android backgrounds, suspends, kills, or recreates its WebView process. Closing the Activity drops unfinished output. Explicit cancellation/discard, successful saving, and normal Activity destruction remove temporary files; a crash or force-stop can leave private-cache remnants until Android evicts them or the app removes stale files. A cancelled Save As picker can be reopened without regeneration. If a provider fails during the final copy, it may have created a partial target file.

Tests:

```sh
node --test tests/audio-export.test.mjs
mkdir -p dist/export-test
javac -d dist/export-test src/org/beuke/localreader/WavExport.java tests/WavExportTest.java
java -Xmx32m -cp dist/export-test org.beuke.localreader.WavExportTest
python3 tests/audio-export-browser.py
```

Java tests validate exact WAV bytes and 128 MiB sequential output with a 32 MiB heap (reusable 128 KiB chunk), cancellation, invalid data and cleanup. The browser test synthesizes real audio, verifies sequential requests and progress, cancellation/retry, navigation, and a mocked Android Save As bridge. Actual Android picker behavior needs device/emulator integration coverage.
