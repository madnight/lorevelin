#!/usr/bin/env bash
# Fetch original, redistributable documents into the instrumentation APK only.
set -euo pipefail
cd "$(dirname "$0")/.."
dest=native-app/build/generated/document-test-assets/documents
mkdir -p "$dest"
fetch() {
  local name="$1" url="$2" sha256="$3" tmp="$dest/$1.part"
  curl --fail --location --silent --show-error --retry 3 --connect-timeout 20 --max-time 120 \
    --max-filesize 67108864 --proto '=https' --proto-redir '=https' \
    --user-agent 'Lorevelin document-import CI (https://github.com/madnight/lorevelin)' \
    "$url" -o "$tmp"
  echo "$sha256  $tmp" | sha256sum -c -
  case "$name" in
    *.pdf) test "$(head -c 5 "$tmp")" = '%PDF-' ;;
    *.epub) unzip -tq "$tmp"; test "$(unzip -p "$tmp" mimetype)" = 'application/epub+zip' ;;
    *) exit 64 ;;
  esac
  mv "$tmp" "$dest/$name"
}
fetch moby-dick.epub https://www.gutenberg.org/ebooks/15.epub3.images cea44e4d66f04639b579ef20c15edf9bd873964827277902f74745a50c0f237b
fetch alice.epub https://www.gutenberg.org/ebooks/11.epub.images d74d6896e5bd7507778ff22fa5503f6135cb431ef9413ce87eb1fe73060e59e2
fetch faust.epub https://www.gutenberg.org/ebooks/21000.epub3.images 472673e4a2edfbfcbf9851bc1e4b98fe58232f5275d4850c315db14619e9c8c4
fetch moby-dick.pdf https://upload.wikimedia.org/wikipedia/commons/6/6e/Moby_Dick.pdf 19a00dc49afe99f684ffb457e64a1164911df3527ce9c20929ea03aa08ed51f5
fetch quantum-interferometry.pdf https://arxiv.org/pdf/2507.21808v3 90611c75d3488d39be5736cf8cca873d36c0ebe4acfe5d6b6f4b915b97ca3d1e
fetch gettysburg.pdf https://upload.wikimedia.org/wikipedia/commons/d/d5/Gettysburg_address_%28IA_gettysburgaddreslinc%29.pdf 3fbb008c4b840b1f4668adec52f7d1e4ede2e621737ae2f013be3fbedd8f4f55
(cd "$dest" && sha256sum *.epub *.pdf | tee SHA256SUMS)

python3 scripts/prepare-sat-test-fixtures.py
