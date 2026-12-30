# Audio export
User-initiated export runs as a foreground WorkManager job. The selected voice is
captured when the job starts. Short text chunks are converted independently and
written as 24 kHz mono PCM16 WAV. Every complete segment is synced and recorded
in an atomic checkpoint. On process restart the writer truncates uncommitted
partial PCM and resumes; conversion never accumulates an entire book in RAM.
Cancel or save through Android Storage Access Framework. A completed WAV remains
in private storage until saved or discarded. One hour of audio is about 165 MiB,
so a long export requires sufficient storage for both copies. WAV file size is
bounded to 4 GiB; Android may additionally limit long-running background work.
