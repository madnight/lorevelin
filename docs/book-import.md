# Book import
Android Storage Access Framework grants access to the selected PDF or EPUB.
Import copies at most 64 MiB to private temporary storage and removes that
temporary file afterwards. EPUB contents are read in spine order without
extracting arbitrary paths. PDFBox extracts text first, using a local scratch
file. Pages without usable text are rendered one at a time (at most four million
pixels) for local Tesseract English/German OCR. Extracted text is capped at two
million characters. Import is cancellable between pages/sections and does not
execute scripts or upload the document.

## Indexed documents and layout reconstruction

PDF pages are reconstructed from bounded glyph geometry, reading two columns in order where a sustained gutter is detected, suppressing repeated page margins, and joining conservatively detected line/page-break hyphenation. Embedded text remains preferred; the existing bounded bitmap and local OCR fallback is retained. EPUB navigation uses both EPUB 2 NCX and EPUB 3 nav targets, including in-document anchors, with spine-order fallback. TXT, HTML and Markdown are parsed locally; HTML is inert, not loaded into a WebView.

Document text is staged incrementally to private storage, with UTF-8 byte and UTF-16 character offsets recorded for each bounded section. Selection of chapters/pages uses this metadata. The reading plan writes a bounded segment index to a temporary file and serves only the visible/current audio segments from disk. Playback and WAV export never need to hold the whole parsed book's text or PCM in memory. Import still extracts the complete document before registering it in the library; this is not a lazy remote document reader. Existing size limits remain in effect. Older unindexed text articles retain their original format and playback path. Interrupted plan construction and import handoffs remove unclaimed temporary files; known staging files older than 24 hours are cleaned once per application process startup.
