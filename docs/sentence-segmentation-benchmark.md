# Sentence segmentation benchmark (2027-01-01)

Compared ICU4J 75.1 (the upstream ICU version used on Android 15/API 35), Apache OpenNLP 2.5.14 with official 1.3.0 German GSD and English EWT models, and the actual sentence-boundary filtering rules from Lorevelin at `c5daadc`. This is a host JVM accuracy benchmark, not an Android device benchmark. No application dependency or behavior was changed.

## Corpus

270 manually labeled passages, 693 sentences and 423 interior sentence boundaries; 186 synthetic stress cases and 84 cleaned Wikipedia paragraphs from 28 articles. German Wikipedia contributed 60 paragraphs from 20 articles, with 169 interior boundaries; English Wikipedia contributed 24 paragraphs from 8 articles, with 69 boundaries. The [suite README](../bench/sentence-segmentation/README.md) describes selection, labeling, revision attribution, licensing, and reproduction.

## German Wikipedia results

| Method | Precision | Recall | Boundary F1 | False splits | Missed splits | Exact paragraphs |
|---|---:|---:|---:|---:|---:|---:|
| Plain ICU | 72.25% | 97.04% | 82.83% | 63 | 5 | 26/60 |
| ICU standard abbreviation filter | 73.30% | 89.35% | 80.53% | 55 | 18 | 21/60 |
| Current Lorevelin (ICU + rules) | 91.11% | 97.04% | 93.98% | 16 | 5 | 46/60 |
| OpenNLP | 74.67% | 99.41% | 85.28% | 57 | 1 | 30/60 |
| OpenNLP + Lorevelin rules | 90.81% | 99.41% | 94.92% | 17 | 1 | 50/60 |

## F1 by corpus

| Method | German Wikipedia | German synthetic | English Wikipedia | English synthetic | Overall |
|---|---:|---:|---:|---:|---:|
| Plain ICU | 82.83% | 75.00% | 97.18% | 87.62% | 82.55% |
| ICU standard abbreviation filter | 80.53% | 68.77% | 98.57% | 91.09% | 80.39% |
| Current Lorevelin (ICU + rules) | 93.98% | 92.68% | 97.18% | 95.83% | 94.28% |
| OpenNLP | 85.28% | 83.33% | 97.87% | 88.46% | 86.81% |
| OpenNLP + Lorevelin rules | 94.92% | 93.33% | 97.87% | 95.83% | 94.98% |

## Interpretation

OpenNLP alone modestly improves over unfiltered ICU for German Wikipedia, but neither handles German date and ordinal punctuation reliably. Existing Lorevelin rules make a much larger improvement. The OpenNLP hybrid gains less than one percentage point of German Wikipedia boundary F1 compared with the current ICU hybrid, avoids four missed boundaries at the cost of one additional false split, and exactly segments four more paragraphs. This small, challenge-enriched sample does not establish a general superiority.

Both hybrids still exhibit weaknesses around legal abbreviations (e.g. Art. and vgl.), middle initials, and some German ordinals (e.g. 21. Deutschen Bundestag and 19. Jahrhunderts). ICU sometimes misses real sentence endings before a numeric year; OpenNLP retrieves some of those but misses other endings, such as a Roman numeral at the end of a sentence. Raw OpenNLP still mis-segments German dates such as 14. März. The per-boundary errors are recorded in the accompanying TSV.

## Host timing

Median warmed JVM time per entire 270-passage corpus (excludes model loading):

| Method | Median milliseconds |
|---|---:|
| Plain ICU | 0.319 |
| ICU standard abbreviation filter | 0.408 |
| Current Lorevelin (ICU + rules) | 7.203 |
| OpenNLP | 1.490 |
| OpenNLP + Lorevelin rules | 8.559 |

These timings do not establish latency or memory use on Android. The two official models are approximately 15 and 20 KB respectively, excluding the Java library and dependencies.

## Recommendation

Keep the existing ICU + rules implementation as the default. Consider OpenNLP + rules only if a larger holdout evaluation and a real Android compatibility/performance trial demonstrate sufficient benefit for the added dependency. Improve the remaining targeted edge cases using tests; do not treat sentence splitting as equivalent to text normalization or pronunciation.

## Reproduce

Run `python3 bench/sentence-segmentation/run.py` from the repository root, or dispatch the Sentence segmentation benchmark workflow in GitHub Actions. [Frozen measured results](benchmarks/sentence-segmentation/2027-01-01/) include metrics, per-case predictions, errors and host timings.
