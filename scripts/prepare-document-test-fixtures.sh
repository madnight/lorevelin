#!/usr/bin/env bash
# Fetch original, redistributable documents into the instrumentation APK only.
set -euo pipefail
cd "$(dirname "$0")/.."
dest=native-app/build/generated/document-test-assets/documents
mkdir -p "$dest"
fetch() {
  local name="$1" url="$2" sha1="${3:-}" tmp="$dest/$1.part"
  curl --fail --location --silent --show-error --retry 3 --connect-timeout 20 --max-time 120 \
    --max-filesize 67108864 --proto '=https' --proto-redir '=https' \
    --user-agent 'Lorevelin document-import CI (https://github.com/madnight/lorevelin)' \
    "$url" -o "$tmp"
  if [[ -n "$sha1" ]]; then echo "$sha1  $tmp" | sha1sum -c -; fi
  case "$name" in
    *.pdf) test "$(head -c 5 "$tmp")" = '%PDF-' ;;
    *.epub) unzip -tq "$tmp"; test "$(unzip -p "$tmp" mimetype)" = 'application/epub+zip' ;;
    *) exit 64 ;;
  esac
  mv "$tmp" "$dest/$name"
}
fetch moby-dick.epub https://www.gutenberg.org/ebooks/15.epub3.images
fetch alice.epub https://www.gutenberg.org/ebooks/11.epub.images
fetch faust.epub https://www.gutenberg.org/ebooks/21000.epub3.images
fetch moby-dick.pdf https://upload.wikimedia.org/wikipedia/commons/6/6e/Moby_Dick.pdf 4fe5a1897fe8b942904ee535a7fd08eb8e44eec6
fetch quantum-interferometry.pdf https://arxiv.org/pdf/2507.21808v3
fetch gettysburg.pdf https://upload.wikimedia.org/wikipedia/commons/d/d5/Gettysburg_address_%28IA_gettysburgaddreslinc%29.pdf a1e7f7309d320923e2936d4bfbe0d6885706f1e7
(cd "$dest" && sha256sum *.epub *.pdf | tee SHA256SUMS)
