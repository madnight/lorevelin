# Sentence boundary detection benchmark

Run from the repository root:

```bash
python3 bench/sentence-segmentation/run.py
```

Requirements: Python 3, Java 21 (Java 17 may also work), network access on the first run to fetch the checksum-pinned Maven artifacts. Subsequent runs with the same cache do not fetch dependencies or Wikipedia. Override `--cache` and `--out` if desired. The manual [GitHub Actions workflow](https://github.com/madnight/lorevelin/actions/workflows/sentence-segmentation-benchmark.yml) runs the same suite only when explicitly dispatched. Normal Android builds, unit tests and CI do not invoke this benchmark.

The benchmark does not add any dependency to the Android application. It compiles the *existing production Kotlin sentence filter* and its model types against a thin adapter around ICU4J 75.1. Google's [Android internationalization table](https://developer.android.com/guide/topics/resources/internationalization) lists ICU 75.1 for Android 15 (API 35). The host library is the same upstream version, but this is not execution in Android ART or a physical-device speed/memory test. OpenNLP 2.5.14 loads the official German GSD and English EWT 1.3.0 models, trained with OpenNLP 2.5.4. No model is downloaded at runtime by the benchmark itself.

## Test corpus

- `synthetic.tsv`: 186 original, manually specified edge cases (138 German, 48 English). Each `|||` separates true sentences. Includes dates, all twelve German month names, ordinals, initials, abbreviations, legal references, decimals and grouped numbers, URLs, times, quotation marks, parentheses, ellipses, paragraph fragments and actual sentence endings after numbers. The synthetic set deliberately stresses failure modes; it is not sampled in proportion to ordinary text.
- `wiki.jsonl`: 84 manually annotated paragraphs from 28 German and English Wikipedia articles, 60 German paragraphs across 20 articles and 24 English paragraphs across 8 articles. Each JSON record identifies exact revision, paragraph ID when available, language, title, source link and gold sentence strings. Text was fetched January 1, 2027 via Wikipedia's REST HTML endpoint and cleaned by removing citation superscripts, markup, `[update]` markers and normalizing whitespace. Selected the first two suitable prose paragraphs (160–1000 characters, with at least two punctuation candidates), plus the first later paragraph satisfying a predetermined punctuation challenge regex or the next eligible paragraph if none. The initial and extension article batches were labeled manually before detector predictions on those batches. Some parenthetical/IPA text remains to represent imported prose. This is a challenge-enriched descriptive sample, not a random population sample. Training overlap with OpenNLP's treebanks is unknown. The synthetic cases were authored after the original Lorevelin rules; the separately labeled Wikipedia data is less directly tailored to the rules.

Gold input is the sentence strings joined by one space, with UTF-16 offsets computed without consulting any engine. Each detector returns interior sentence boundary positions after trailing whitespace is removed. Final paragraph ends are excluded, avoiding inflating precision through inevitable boundaries. Boundary F1, precision, recall, false splits (FP), missed boundaries (FN) and exact paragraph match rate are reported. Grouped statistics distinguish Wikipedia versus synthetic and German versus English. Each prediction and error is saved by case ID, enabling regression analysis without requiring repeated downloads.

### Wikipedia attribution and license

Wikipedia excerpts are by the contributors to each article listed in `wiki.jsonl`, linked there to their exact revision and article history. The Wikipedia text is licensed under [Creative Commons Attribution-ShareAlike 4.0](https://creativecommons.org/licenses/by-sa/4.0/) (CC BY-SA 4.0); the extraction and sentence annotations of the excerpts are provided under the same license. The separate synthetic cases, benchmark code and other original project code remain under the project's MIT license. No third-party model is redistributed in this repository.

## Compared methods

- `icu`: plain ICU sentence iterator.
- `icu-standard`: ICU locale with CLDR standard abbreviation suppression (`-u-ss-standard`).
- `lorevelin`: current production Kotlin boundary veto applied to the plain ICU iterator.
- `opennlp`: statistical OpenNLP sentence detector alone (language-specific models).
- `opennlp-rules`: OpenNLP candidate boundaries with the same production Kotlin veto applied. This is experimental and not integrated into the app.

Speed is measured only on the already-loaded, warmed host JVM; three rotated rounds of 25 full-corpus passes, median time per pass. It excludes model load, compilation, file I/O and synthesis. It is not a mobile performance claim. Text normalization and phoneme/voice quality are **not** scored by this suite.

Results are in `build/sbd-benchmark/results/` by default, including `metrics.json`, `predictions.tsv`, `errors.tsv`, `timing.tsv` and the input file. See [the dated report](../../docs/sentence-segmentation-benchmark.md).
