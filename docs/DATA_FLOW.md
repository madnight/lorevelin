# Data flow, state and recovery

| Operation | Owner and successful transition | Failure or interruption |
|---|---|---|
| Import | `ImportManager`: Idle → Running → Done(id). A parser produces text; `LibraryStore.add` writes the body, commits the index and publishes a snapshot. The UI acknowledges the result. | Parser/storage exceptions publish Failed. Cancellation propagates and unwinds the active job before a replacement is admitted. An Activity rotation is not process death: the former keeps the job, the latter does not. |
| Open library | `LibraryStore.initialize` restores the index or streams legacy entries into stable slots before publishing schema 2. | Failed migration removes bodies staged by that attempt and retains the legacy source. The UI offers Retry. An unreadable index is not treated as an empty library. |
| Listen or seek | The UI sends a media command. `ReadingService` saves and resets the previous session, computes a plan and prepares a clip at the selected position. The player drives an in-memory `PlaybackSnapshot`. | A failure can pause playback; ordinary periodic snapshots should not erase its error. Periodic and transition checkpoints persist progress. They do not guarantee the last instant before abrupt termination. |
| Cold resume | The service resolves `lastId`, voice and position. `ResumeClipStore` checks article, speaker, segment and text digest before using the cached audio. | A cache miss triggers synthesis. No clip is a normal state; an absent clip is not proof that the article was deleted. |
| Export and save | `ExportWorker` syncs segment PCM, then persists `(next, bytes)`. Successful work exposes a private WAV as Ready. A separate Save copies it to a picker URI. | Rescheduled work truncates any tail beyond its committed offset. A failed destination copy retains the private source, but the destination provider can contain a partial copy. Save is not a cross-provider transaction. |

`LibraryState.ready` distinguishes an uninitialized library from a genuinely empty one. Filtering, the visible text window and a slider drag are presentation state; they must not advance durable progress on their own. `lastId` is a resumption choice, not the currently visible row. Changing a non-playing article's voice should not steal that choice.

See [ownership and dispatchers](CONCURRENCY.md), [terms](DOMAIN_MODEL.md) and [architecture](ARCHITECTURE.md).
