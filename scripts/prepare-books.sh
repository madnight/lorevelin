#!/usr/bin/env bash
# Reproducibly acquire locally served book import libraries and OCR data.
set -euo pipefail
cd "$(dirname "$0")/.."
base="$PWD/book-deps"
dest="$PWD/assets/book-vendor"
if [[ -f "$dest/.prepared-v1" && -f "$dest/pdf/pdf.worker.min.mjs" && -f "$dest/ocr/lang/deu.traineddata.gz" ]]; then exit 0; fi
cd "$base"
export npm_config_cache="${npm_config_cache:-$base/.npm}"
npm ci --ignore-scripts --no-audit --no-fund
mkdir -p "$dest"
cd "$dest"
mkdir -p pdf ocr/core ocr/lang zip licenses
n="$base/node_modules"
cp "$n/pdfjs-dist/legacy/build/"{pdf.min.mjs,pdf.worker.min.mjs} pdf/
mkdir -p pdf/cmaps pdf/standard_fonts
cp "$n/pdfjs-dist/cmaps/"*.bcmap pdf/cmaps/
cp "$n/pdfjs-dist/standard_fonts/"* pdf/standard_fonts/
cp "$n/@zip.js/zip.js/dist/zip-no-worker.min.js" zip/zip.min.js
cp "$n/tesseract.js/dist/"{tesseract.esm.min.js,worker.min.js,worker.min.js.LICENSE.txt,tesseract.min.js.LICENSE.txt} ocr/
for flavor in lstm simd-lstm; do
 cp "$n/tesseract.js-core/tesseract-core-$flavor.wasm.js" "$n/tesseract.js-core/tesseract-core-$flavor.wasm" ocr/core/
done
for lang in eng deu; do
 cp "$n/@tesseract.js-data/$lang/4.0.0_best_int/$lang.traineddata.gz" ocr/lang/
 cp "$n/@tesseract.js-data/$lang/README.md" "licenses/tesseract-$lang-data.md"
done
cp "$n/pdfjs-dist/LICENSE" licenses/PDFJS-APACHE-2.0.txt
cp "$n/@zip.js/zip.js/LICENSE" licenses/ZIPJS-BSD-3-CLAUSE.txt
cp "$n/tesseract.js/LICENSE.md" licenses/TESSERACT-JS-APACHE-2.0.md
cp "$n/tesseract.js-core/LICENSE" licenses/TESSERACT-CORE-APACHE-2.0.txt
# Training data derived from Tesseract tessdata-best (Apache 2.0); npm wrapper MIT.
cp "$n/tesseract.js-core/LICENSE" licenses/TESSDATA-APACHE-2.0.txt
touch .prepared-v1
