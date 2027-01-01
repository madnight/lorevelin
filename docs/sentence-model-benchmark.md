# CPU decision / sentence segmentation benchmark (2027-01-01)

**Conclusion:** Punctuation-constrained SaT-3L-SM scored 98.33% boundary F1 overall versus the current 94.28% ICU + rules. It made no errors on all 84 Wikipedia passages, including the 60 German passages. It is materially heavier than ICU and sometimes misses real sentence endings after English numbers, dates and URLs in the synthetic tests. The 4-bit **embedding-only** experiment reduces assets to 142.43 MiB, retaining 98.09% overall F1. The original model and both compressed experiments are CPU-host tests, not Android device results. No app/tracked code was changed.

## Setup and methods

- Exact Lorevelin corpus at source commit `27ca64738327eefdc944f416fae8ac9c2585e5f4`: 270 passages, 423 gold interior sentence boundaries, 58,077 characters, 186 synthetic stress cases and 84 cleaned Wikipedia paragraphs. See existing `bench/sentence-segmentation/README.md`; Wikipedia attribution and CC BY-SA 4.0 remain with that corpus.
- Reused its `read_rows()` and `score()` for UTF-16 offsets, joining labeled sentences with a single space, excluding final document boundary. Test corpus is descriptive, small, and challenge-enriched. Public model training overlap is unknown. All 423 gold positions are covered by 692 punctuation candidates (run of `.?!…`, optional closing quotes/brackets, excluding final passage end); no threshold tuning was done on the test corpus.
- [Jeff-1](https://github.com/Gestalt-Lab/jeff/blob/main/RELEASE_JEFF1.md) is a Qwen3 4B model + rank-16 LoRA adapter; not executed because it is far too large for the intended low-resource CPU use. No claims about its sentence-splitting accuracy are made.
- [Decima-small](https://huggingface.co/amyrmahdy/decima-small/tree/480c4ea9e54f2946b947fb3ceb3c7cc7ece77522): pretrained 122M-param INT8 decision model using the official CPU runtime `decima-ai==2.5.1`. One prompt per candidate, max 128 characters each side, punctuation surrounded by `[ ]`, separate English/German localized questions/options, argmax, no tuning. Model card labels Apache 2.0 but warns training data include non-commercial datasets; check licensing before product use.
- [NNSplit](https://github.com/dell-research-harvard/nnsplit/tree/12d648ff9d48224c42b9e62400b934f042f77160): pretrained MIT byte-level LSTM, default 0.8 threshold, 500-byte windows, 250-byte stride, 5-byte padding both ends, overlap scores averaged. ONNX models for German and English, direct CPU runner replicates upstream preprocessing and UTF-8 output projection. Separate unrestricted and punctuation-constrained results.
- [SaT-3L-SM](https://huggingface.co/segment-any-text/sat-3l-sm/tree/137da054051ad9f1eac42025f758db4ac9f22535): MIT, official optimized ONNX graph with FP16 weights and native XLM-R tokenizer [revision](https://huggingface.co/facebookAI/xlm-roberta-base/tree/e73636d4f797dec63c3081bb6ed5c7b0bb3f2089), `wtpsplit-lite==0.2.0`. Default SM threshold **0.25** applied to sigmoid of logits, 512-token block limit (510 content + BOS/EOS), 256-token stride and uniform averaging of overlap logits. All native boundaries and punctuation-restricted boundaries scored; marking candidate at its end if any character from the punctuation run/closing quote has probability above threshold produces the same predictions as exact punctuation restriction here.
- SaT qembed8 and qembed4 are **local experimental model transformations**, not published upstream quantized models. Transformer and other weights remain FP16; only 250,002 × 768 word embedding table compressed, symmetric scale per row. 8-bit uses INT8 Gather and FP16 Cast/Mul dequantization of gathered rows. 4-bit packs two values in UINT8; Gather → Cast(INT32) → Mod/Div → Unsqueeze/Concat/Reshape → Sub → Cast(FP16)/Mul. No custom arithmetic operator; original model's existing fused ONNX operators remain. Verified with ORT CPU EP. Not certified for XNNPACK, QNN, NNAPI, or Android. Verify operator build support/partitioning and 16 KiB compatibility on target hardware; model execution fallback could affect memory/latency.
- Tiny task-specific decision classifier uses 32,768 hashed contextual features (CRC32) and 1 logistic weight per feature, trained only on pinned UD German GSD/English EWT train splits (13,813 German + 12,542 English sentences after removing two exact overlap sentences from English; zero German exact overlaps). German lacks document IDs, so adjacent train sentences approximate surrounding context; English uses document grouping. Whole benchmark corpus evaluation-only, no tuning. Similar training source to OpenNLP; domain/near-duplicate overlap unknown. UD dataset license CC BY-SA 4.0; do not assume weights can be distributed without reviewing training-source licenses. No trained weight file included.

## Accuracy (boundary F1)

| Method | German Wiki | German stress | English Wiki | English stress | Overall | FP | FN | Exact passages |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Plain ICU (frozen prior host JVM) | 82.83% | 75.00% | 97.18% | 87.62% | 82.55% | 166 | 9 | 144/270 |
| ICU + Lorevelin rules (frozen prior JVM) | 93.98% | 92.68% | 97.18% | 95.83% | 94.28% | 39 | 11 | 229/270 |
| OpenNLP + rules (frozen prior JVM) | 94.92% | 93.33% | 97.87% | 95.83% | 94.98% | 37 | 7 | 237/270 |
| Decima-small INT8, binary | 54.42% | 43.11% | 20.78% | 45.00% | 45.50% | 144 | 256 | 33/270 |
| Tiny UD-trained binary logistic | 87.50% | 83.23% | 99.27% | 93.62% | 88.37% | 100 | 9 | 185/270 |
| NNSplit, all | 94.80% | 85.71% | 92.96% | 90.72% | 91.23% | 36 | 38 | 211/270 |
| NNSplit, punctuation-only | 96.76% | 86.72% | 97.06% | 93.62% | 93.33% | 17 | 38 | 222/270 |
| SaT-3L-SM, all | 97.97% | 96.77% | 99.28% | 87.36% | 96.71% | 16 | 12 | 247/270 |
| SaT-3L-SM, punctuation-only | **100.00%** | **98.18%** | **100.00%** | 89.41% | **98.33%** | 2 | 12 | 256/270 |
| SaT qembed8, punctuation-only | 100.00% | 98.18% | 100.00% | 89.41% | 98.33% | 2 | 12 | 256/270 |
| SaT qembed4, punctuation-only | 99.71% | 98.18% | 100.00% | 88.10% | 98.09% | 3 | 13 | 254/270 |

Punctuation SaT and qembed8 precision 99.52%, recall 97.16%; exactly matching original SaT boundary decisions across every passage, including all-boundary and candidate-max modes. qembed4 makes one German Wiki false split and one additional English synthetic missed boundary; 11 of 810 recorded per-method passage records differ from original (same prediction can appear in three modes).

German date stress category (19 passages): plain ICU 4/19 exact, ICU+rules 17/19, OpenNLP+rules 17/19, NNSplit constrained 16/19, tiny logistic 10/19; all SaT versions **19/19** exact. `Am 6. Dezember kommt der Nikolaus. Am nächsten Tag beginnt die Schule.` is segmented correctly by SaT. However, the genuine boundary in `Die Zahl ist 6. Dezember ist ein Monat.` (`synthetic-084`) is missed by SaT. Further misses include true boundaries after terminal `3.14.`, `5.25.`, `1.2.34.`, file paths and URLs; emoji following punctuation and ellipses are also weak cases. See prediction files.

## Compute and model footprint

Single-thread ORT 1.27.0 CPU EP, Python 3.12.16 on AMD EPYC 9V74 cloud host (9 visible virtual cores, only one inference thread). Timing includes tokenizer/pre/post-processing and warmed inference, excluding load and file I/O. Median of three full-corpus passes, except Decima one full pass (warmed). RSS is total process peak including Python/runtime; NNSplit has both language models loaded, and the original Decima runner includes tokenizer/transformers. Tiny classifier measured in a separate evaluation process, excluding training. Not APK size or an Android RAM/latency claim.

| Method | Model assets (MiB) | Corpus wall time (ms) | Passage/candidate median (ms) | p95 (ms) | Peak RSS (MiB) | Cold model load (ms) |
|---|---:|---:|---:|---:|---:|---:|
| ICU + rules (prior JVM, not same measurement) | no model | 7.203 | - | - | - | - |
| OpenNLP + rules (prior JVM) | ~0.034 model, excludes Java library | 8.559 | - | - | - | - |
| Tiny UD classifier | 0.125 | 38.800 | .0526/candidate | .0778 | 31.2 | .115 |
| NNSplit (DE + EN) | 7.751 | 1,115.403 | 1.168/passage | 16.077 | 85.7 | 50.2 |
| Decima-small INT8 | 137.504 | 22,413.021 | 25.408/candidate | 49.237 | 629.9 | 3,319.4 |
| SaT-3L-SM official | 416.616 | 6,961.999 | 9.228/passage | 85.940 | 1,122.7 | 1,121.8 |
| SaT qembed8 | 233.984 | 7,003.227 | 9.051/passage | 87.954 | 760.3 | 740.6 |
| SaT qembed4 | 142.431 | 7,016.508 | 9.422/passage | 86.470 | 577.2 | 709.4 |

The pure binary general decision approach is considerably less accurate and slower as prompted. SaT parses all possible positions in one inference per passage, then candidates are selected. Its optimized ONNX actually has `input_ids`: INT64 `[batch,seq]`, `attention_mask`: FLOAT16 `[batch,seq]`, `logits`: FLOAT16 `[batch,seq,1]`, not automatically Float32. Kotlin implementation would need correct types, actual tokenizer offsets mapped to original UTF-16, BOS/EOS and correct padding, long-input windowing/averaging, stable sigmoid/default threshold, safe ORT session and tensor lifetimes, bounded queues and lazy model loading. Existing Lorevelin ONNX Runtime could be reused; verify actual mobile operator support, latency, peak PSS/RSS alongside TTS, loading/cancellation and real holdout corpora before integration. Keep ICU + rules as the default until this is proven. Consider optional SaT language-neutral pack (qembed4/qembed8 need separate review) for accuracy-sensitive users; NNSplit is far smaller but overall accuracy does not beat current rules in this test. An exploratory post-hoc policy using SaT for German and ICU+rules for English gives 98.47% overall here, but selection after seeing test scores requires an independent holdout before treating it as better.

## Reproduction

Use Python 3.12, an isolated virtual environment, and current public repo corpus. These scripts do not run in routine CI and do not bundle third-party models, training data or benchmark text.

```bash
# Run from bench/sentence-models; point BENCH at existing Lorevelin corpus.
BENCH=/path/to/lorevelin/bench/sentence-segmentation
MODELS=/tmp/sbd-model-files
OUT=/tmp/sbd-model-results
python3 -m venv /tmp/sbd-model-env
/tmp/sbd-model-env/bin/pip install -r requirements-models.txt
bash fetch-models.sh "$MODELS"  # downloads ~600 MiB; validates SHA-256
export OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 TOKENIZERS_PARALLELISM=false
P=/tmp/sbd-model-env/bin/python
"$P" bench_decision.py --bench "$BENCH" --models "$MODELS" --engine nnsplit --out "$OUT"
"$P" bench_decision.py --bench "$BENCH" --models "$MODELS" --engine decima --out "$OUT"
"$P" bench_sat.py --bench "$BENCH" --models "$MODELS" --out "$OUT"
for q in 8 4; do
  mkdir -p "$MODELS/sat-qembed$q"
  cp "$MODELS/sat/config.json" "$MODELS/sat-qembed$q/config.json"
  script=quantize_sat_embedding.py
  [[ "$q" != 4 ]] || script=quantize_sat_embedding4.py
  "$P" "$script" "$MODELS/sat/model_optimized.onnx" "$MODELS/sat-qembed$q/model_optimized.onnx"
  "$P" bench_sat.py --bench "$BENCH" --models "$MODELS" --out "$OUT" --model-dir "sat-qembed$q" --label "sat-3l-sm-qembed$q"
done
python3 -m venv /tmp/sbd-tiny-env
/tmp/sbd-tiny-env/bin/pip install -r requirements-tiny.txt
/tmp/sbd-tiny-env/bin/python bench_tiny_classifier.py --bench "$BENCH" --models "$MODELS" --out "$OUT" --train
/tmp/sbd-tiny-env/bin/python bench_tiny_classifier.py --bench "$BENCH" --models "$MODELS" --out "$OUT"
```
Model-file SHA-256 and exact sizes, corpus timing runs, cold-load time, precision, recall, F1, false splits and missed boundaries and per-passage predicted UTF-16 offsets are stored in `docs/benchmarks/sentence-models/2027-01-01/`. `frozen-jvm-baseline-metrics.json` is copied from the repository's existing January 1 benchmark and not rerun as part of this comparison.

### Native tokenizer projection check

The Android implementation uses the upstream native SentencePiece model (4.83 MiB), not the faster-tokenizer JSON (roughly 16 MiB). A raw desktop CPU ONNX/SentencePiece replay of the exact native token-ID mapping and punctuation projection matched all 270 frozen candidate-max predictions (410 true positives, 3 false positives, 13 false negatives; 98.086% F1) in 6.97 seconds with 343,112 KiB peak process RSS. On ten independently authored German/English examples in `bench/sentence-models/holdout.json`, nine were exact. The known miss is a sentence immediately after 3.14159. These are desktop checks, not Android device timings.

The app's Android instrumentation checks frozen corpus and holdout parity, first-pass latency, warm inference time, measured PSS sampling overhead and sampled peak memory, actual TTS combined with neural segmentation, and seek/reopen on a book-sized plan. CPU results are device-dependent; default ICU remains unchanged.
