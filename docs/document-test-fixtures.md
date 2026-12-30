# Real-document import regressions

The regular Android CI downloads six original documents to the instrumentation APK's
generated assets, then runs the production BookImporter on the offline Android 15 emulator.
They are **not included in production APKs**. Run the same preparation locally with
`bash scripts/prepare-document-test-fixtures.sh` before assembling the instrumentation APK.
The script checks file format and verifies pinned SHA-256 checksums for all six downloads.
Download or fixture failure fails CI rather than skipping coverage. If a publisher updates an EPUB,
review the replacement against the source, update its checksum deliberately, and rerun all tests.

| Fixture | Source and rights | Coverage |
| --- | --- | --- |
| Moby-Dick EPUB | [Project Gutenberg #15](https://www.gutenberg.org/ebooks/15), Herman Melville (1851), public domain | Full novel, EPUB 3, early/middle/final passages |
| Alice's Adventures in Wonderland EPUB | [Project Gutenberg #11](https://www.gutenberg.org/ebooks/11), Lewis Carroll (1865), public domain | EPUB 2, illustrated chapters and reading order |
| Faust EPUB | [Project Gutenberg #21000](https://www.gutenberg.org/ebooks/21000), Johann Wolfgang von Goethe (1808), public domain | German language, diacritics, verse, ending |
| Moby-Dick PDF | [Standard Ebooks edition on Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Moby_Dick.pdf), public-domain text, CC0 1.0 edition | 599 pages, full narrative, independently typeset |
| Scientific PDF | [Quantum interferometry in external gravitational fields, arXiv:2507.21808v3](https://arxiv.org/abs/2507.21808v3), Thomas B. Mieling, Thomas Morling, Christopher Hilweg, Philip Walther, Phys. Rev. A 112, 062211 (2025), DOI [10.1103/8dsx-jt6b](https://doi.org/10.1103/8dsx-jt6b), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); unmodified | 20-page two-column scientific paper |
| Gettysburg Address PDF | [Wikimedia Commons archival copy](https://commons.wikimedia.org/wiki/File:Gettysburg_address_(IA_gettysburgaddreslinc).pdf) of the Internet Archive Lincoln Financial Foundation Collection, Abraham Lincoln (1863), ca. 1900 printed card, public domain | Historical scan with an embedded OCR layer |

These tests check minimum text length, sequential and complete progress, known ordered
prose excerpts, and metadata for EPUBs. They complement the synthetic EPUB-order and
mixed text/image PDF tests, including actual offline OCR. PDF extraction preserves the content-stream
order instead of sorting glyphs across independent columns. They do not prove exact extraction
of every character, arbitrary scientific equation, or all possible PDF layouts.
The copyrighted modern paper is licensed separately; the app's MIT license does not apply
to the external fixtures. Project Gutenberg's original notices are preserved.
