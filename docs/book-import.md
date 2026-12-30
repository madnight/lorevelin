# Book import
Android Storage Access Framework grants access to the selected PDF or EPUB.
Import copies at most 64 MiB to private temporary storage and removes that
temporary file afterwards. EPUB contents are read in spine order without
extracting arbitrary paths. PDFBox extracts text first, using a local scratch
file. Pages without usable text are rendered one at a time (at most four million
pixels) for local Tesseract English/German OCR. Extracted text is capped at two
million characters. Import is cancellable between pages/sections and does not
execute scripts or upload the document.
