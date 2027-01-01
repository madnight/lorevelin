# Optional offline SaT model and tokenizer

- SaT-3L-SM (the model from [wtpsplit](https://github.com/segment-any-text/wtpsplit), pretrained [model card](https://huggingface.co/segment-any-text/sat-3l-sm/tree/137da054051ad9f1eac42025f758db4ac9f22535)). Original model licensed MIT, copyright (c) 2024 Benjamin Minixhofer, Markus Frohmann, Igor Sterner. This app bundles a changed model: symmetric per-row packed INT4 word embeddings only; original transformer weights remain FP16. Reproducible script and checksums are in `scripts/prepare-sat-assets.py` and `scripts/quantize-sat-embedding.py`. See `docs/sentence-model-benchmark.md` for measured accuracy and limitations.
- XLM-RoBERTa base SentencePiece tokenizer, [upstream pinned model](https://huggingface.co/facebookAI/xlm-roberta-base/tree/e73636d4f797dec63c3081bb6ed5c7b0bb3f2089), MIT, copyright (c) Facebook, Inc. and its affiliates. Only the tokenizer model is bundled separately.
- SentencePiece 0.2.1, [pinned source](https://github.com/google/sentencepiece/tree/31646a467d2051eb904e0b45de3a73e91fe1c1e3), Apache-2.0, copyright 2016 Google Inc. Its original license and dependency licenses are packaged unchanged in `assets/licenses/`.

## MIT License (SaT and XLM-RoBERTa)

Copyright (c) 2024 Benjamin Minixhofer, Markus Frohmann, Igor Sterner

Copyright (c) Facebook, Inc. and its affiliates.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
