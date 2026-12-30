# Domain model and terminology

| Term | Meaning and invariant |
|---|---|
| `ImportedArticle` | Title, text, inferred or declared language and optional URL before admission to the library. It has no persistent ID. |
| `Article` | Index metadata keyed by a canonical UUID. The body is a separate file; listing titles should not load books. A voice ID can override the article language. |
| `VoiceLanguage` / `Voice` | A bundled language model and one of its named speakers. An unsupported persisted ID resolves to the first speaker of the article language. |
| `Segment` | One synthesis input, at most 500 UTF-16 units. Its `paragraph` flag denotes the first chunk in a nonblank input line. A line may produce many segments. |
| `ReadingPlan` | Ordered segments with cumulative character offsets. Splitting respects sentence and word boundaries where possible, caps chunks at 50 words and splits long tokens without bisecting a valid surrogate pair. |
| `Position` | Segment index and fractional offset within that segment. `(segmentCount, 0)` denotes the end. |
| Progress | A fraction in `[0,1]` weighted by segment text length, not a byte offset or elapsed seconds. Blank plans map to zero. Exact saved boundaries must seek to the next segment, not the previous one. |
| PCM window | Half-open indices into one model output. Leading padding is retained on the first phoneme part. Export checkpoints count **PCM bytes**, excluding the 44-byte WAV header. |

For example, if segment lengths are 15 and 7, the second segment starts at `15 / 22.0`. The reader can find it without decoding audio. `Article.seconds` estimates word-count duration, whereas the player derives the within-segment fraction from actual audio time. Do not use the estimate to reconstruct a file offset.

Code: [reader model](../native-app/src/main/kotlin/org/beuke/localreader/ReaderModel.kt), [chunking](../native-app/src/main/kotlin/org/beuke/localreader/TextSegmentation.kt), [PCM window](../native-app/src/main/kotlin/org/beuke/localreader/PcmWindow.kt). See [data flow](DATA_FLOW.md) and [index](README.md).
