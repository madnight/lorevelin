package org.beuke.localreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.zip.ZipFile
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/** Offline PDF and EPUB parsing, with page-local OCR fallback. */
class BookImporter(
    private val context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        const val MAX_FILE = 64L * 1024 * 1024
        const val MAX_PIXELS = 4_000_000L
        private const val MAX_EPUB_ENTRIES = 10_000
        private const val EPUB_BUFFER_BYTES = 32 * 1024
        private const val PDF_LAYOUT_CACHE = 5
        private const val MIN_EMBEDDED_LETTERS = 12
    }

    /** Read the display filename exposed by the Android document provider. */
    private fun title(uri: Uri): String {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) return c.getString(0)?.take(MAX_TITLE_LENGTH) ?: "Imported book" }
        return "Imported book"
    }

    /** Copy a selected document into bounded temporary storage and parse it off the main thread. */
    suspend fun import(uri: Uri, mimeHint: String? = null, onProgress: (Int, Int) -> Unit): ImportedArticle =
        stagedImport(context.cacheDir, io) { output ->
            val name = title(uri)
            val providerType = context.contentResolver.getType(uri).orEmpty()
            val type = if (providerType.isBlank() || providerType == "application/octet-stream")
                mimeHint.orEmpty() else providerType
            val file = File.createTempFile("book-", ".import", context.cacheDir)
            try {
                val stream =
                    context.contentResolver.openInputStream(uri)
                        ?: throw IOException("Cannot open selected file")
                stream.use { input ->
                    file.outputStream().use { out ->
                        var bytes = 0L
                        val buffer = ByteArray(FILE_BUFFER_BYTES)
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > MAX_FILE) throw IOException("Document exceeds 64 MiB limit")
                            out.write(buffer, 0, n)
                        }
                    }
                }
                parseInternal(file, name, type, onProgress, target = ParseTarget(output, false))
            } finally {
                file.delete()
            }
        }

    /** Exercise the production staged parser with a local fixture, without an Android picker. */
    internal suspend fun parseStaged(
        file: File,
        name: String,
        type: String,
        onProgress: (Int, Int) -> Unit,
    ): ImportedArticle = stagedImport(context.cacheDir, io) { output ->
        parseInternal(file, name, type, onProgress, target = ParseTarget(output, false))
    }

    /** Dispatch a local document to its EPUB or PDF parser. */
    internal suspend fun parse(
        file: File,
        name: String,
        type: String,
        onProgress: (Int, Int) -> Unit,
    ): ImportedArticle {
        return parseInternal(file, name, type, onProgress,
            ParseTarget(File.createTempFile("book-body-", ".part", context.cacheDir), true))
    }

    /** Production imports return a private staged body, not a fully materialized String. */
    private suspend fun parseInternal(
        file: File, name: String, type: String, onProgress: (Int, Int) -> Unit, target: ParseTarget,
    ): ImportedArticle {
        val (output, materialize) = target
        var transferred = false
        try {
            require(file.length() in 1..MAX_FILE)
            val result = DocumentWriter(output).use { writer ->
                when {
                    name.endsWith(".epub", true) || type == "application/epub+zip" ->
                        epub(file, name, onProgress, writer, materialize)
                    name.endsWith(".pdf", true) || type == "application/pdf" ->
                        pdf(file, name, onProgress, writer, materialize)
                    name.substringAfterLast('.').lowercase() in setOf("txt", "html", "htm", "md", "markdown") ||
                        type in setOf("text/plain", "text/html", "application/xhtml+xml",
                            "text/markdown", "text/x-markdown", "application/markdown") ->
                        plain(file, name, type, writer, materialize).also { onProgress(1, 1) }
                    else -> throw IOException("Select a PDF, EPUB, TXT, HTML, or Markdown file")
                }
            }
            transferred = !materialize
            return result
        } finally {
            if (!transferred) output.delete()
        }
    }

    /** Local text formats are bounded before decoding; HTML is parsed inertly without fetching. */
    private fun plain(
        file: File, name: String, type: String, writer: DocumentWriter, materialize: Boolean,
    ): ImportedArticle {
        require(file.length() <= MAX_BODY_BYTES) { "Text document exceeds 8 MiB limit" }
        val html = type in setOf("text/html", "application/xhtml+xml") ||
            name.endsWith(".html", true) || name.endsWith(".htm", true)
        val raw = file.readBytes()
        val text = when {
            html -> {
                val parsed = Jsoup.parse(raw.inputStream(), null, "")
                parsed.select("script,style,svg,nav,header,footer,aside").remove()
                parsed.body().wholeText()
            }
            raw.size >= 2 && raw[0] == 0xff.toByte() && raw[1] == 0xfe.toByte() ->
                raw.toString(Charsets.UTF_16LE).removePrefix("\uFEFF")
            raw.size >= 2 && raw[0] == 0xfe.toByte() && raw[1] == 0xff.toByte() ->
                raw.toString(Charsets.UTF_16BE).removePrefix("\uFEFF")
            else -> Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString().removePrefix("\uFEFF")
        }
        val prose = if (type in setOf("text/markdown", "text/x-markdown", "application/markdown") ||
            name.endsWith(".md", true) || name.endsWith(".markdown", true))
            text.replace(Regex("(?m)^#{1,6} +"), "").replace(Regex("!?\\[([^]\\n]*)]\\([^)]*\\)"), "$1")
            else text
        val language = VoiceLanguage.detect(prose)
        writer.append(name.substringBeforeLast('.'), prose)
        return writer.result(name.substringBeforeLast('.'), language, materialize)
    }

    /** Read a bounded ZIP entry from the EPUB without extracting arbitrary paths. */
    private fun epubEntry(zip: ZipFile, path: String): String {
        require(path.isNotBlank() && !path.startsWith('/') && path.split('/').none { it == ".." }) {
            "Invalid EPUB path"
        }
        val e = zip.getEntry(path) ?: throw IOException("EPUB entry not found")
        require(e.size in 0..MAX_BODY_BYTES) { "EPUB section exceeds limit" }
        return zip.getInputStream(e).use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(EPUB_BUFFER_BYTES)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                require(out.size() + n <= e.size)
                out.write(buf, 0, n)
            }
            val bytes = out.toByteArray()
            require(bytes.size.toLong() == e.size)
            bytes.toString(Charsets.UTF_8)
        }
    }

    /** Read the EPUB spine in publication order and extract its chapter text. */
    private suspend fun epub(
        file: File,
        name: String,
        progress: (Int, Int) -> Unit,
        writer: DocumentWriter,
        materialize: Boolean,
    ): ImportedArticle =
        withContext(io) {
            ZipFile(file).use { zip ->
                require(zip.size() <= MAX_EPUB_ENTRIES) { "Too many EPUB entries" }
                val container =
                    Jsoup.parse(epubEntry(zip, "META-INF/container.xml"), "", Parser.xmlParser())
                val root =
                    container.selectFirst("rootfile")?.attr("full-path")?.takeIf(String::isNotBlank)
                        ?: throw IOException("No EPUB package")
                val opf = Jsoup.parse(epubEntry(zip, root), "", Parser.xmlParser())
                val metadataTitle =
                    opf.selectFirst("dc|title")?.text()?.takeIf(String::isNotBlank)
                        ?: name.substringBeforeLast('.')
                val lang = opf.selectFirst("dc|language")?.text().orEmpty()
                val manifest =
                    opf.select("manifest > item").associate { it.attr("id") to it.attr("href") }
                val spine = opf.select("spine > itemref").filter { it.attr("linear") != "no" }
                require(spine.size in 1..DocumentWriter.MAX_SECTIONS) { "Invalid EPUB reading order" }
                val base = URI("https://epub.invalid/" + root)
                val toc = epubToc(opf, base) { epubEntry(zip, it) }
                for ((i, ref) in spine.withIndex()) {
                    ensureActive()
                    val href =
                        manifest[ref.attr("idref")] ?: throw IOException("Missing EPUB section")
                    val uri = base.resolve(href)
                    require(uri.host == "epub.invalid" && uri.scheme == "https") {
                        "External EPUB content not supported"
                    }
                    val path = uri.path.removePrefix("/")
                    val html = Jsoup.parse(epubEntry(zip, path))
                    html
                        .select(
                            "script,style,svg,nav,header,footer,aside,figure,table,.footnote," +
                                "[role=doc-noteref],[role=doc-footnote],sup"
                        )
                        .remove()
                    val fallback = html.selectFirst("h1,h2,h3")?.text()?.takeIf(String::isNotBlank)
                        ?: "Chapter ${i + 1}"
                    epubSections(html.body(), toc[path].orEmpty(), fallback).forEach { (heading, prose) ->
                        writer.append(heading, prose)
                    }
                    progress(i + 1, spine.size)
                }
                writer.result(metadataTitle, lang.takeIf(String::isNotBlank)?.let { VoiceLanguage.fromTag(it) },
                    materialize)
            }
        }

    /** Stage the bundled English and German OCR data in private storage. */
    private fun ocrData(): File {
        val root = File(context.filesDir, "ocr-v1")
        val dir = File(root, "tessdata").apply { mkdirs() }
        for (lang in listOf("eng", "deu")) {
            val out = File(dir, "$lang.traineddata")
            if (out.isFile) continue
            val tmp = File(dir, "$lang.part")
            context.assets.open("tessdata/$lang.traineddata").use { input ->
                tmp.outputStream().use { input.copyTo(it, FILE_BUFFER_BYTES) }
            }
            if (!tmp.renameTo(out)) throw IOException("Unable to stage local OCR")
        }
        return root
    }

    /** Extract embedded page text first, using bounded local OCR when a page lacks usable text. */
    private suspend fun pdf(
        file: File,
        name: String,
        progress: (Int, Int) -> Unit,
        writer: DocumentWriter,
        materialize: Boolean,
    ): ImportedArticle =
        withContext(io) {
            PDFBoxResourceLoader.init(context)
            var ocr: TessBaseAPI? = null
            try {
                PDDocument.load(
                        file,
                        MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir),
                    )
                    .use { doc ->
                        require(!doc.isEncrypted && doc.numberOfPages <= DocumentWriter.MAX_SECTIONS) {
                            "Encrypted or oversized PDF not supported"
                        }
                        val layouts = LinkedHashMap<Int, PdfLayout>()
                        fun layout(n: Int): PdfLayout {
                            layouts[n]?.let { return it }
                            if (layouts.size >= PDF_LAYOUT_CACHE) layouts.remove(layouts.keys.first())
                            return extractPdfLayout(doc.getPage(n)).also { layouts[n] = it }
                        }
                        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                            descriptor ->
                            PdfRenderer(descriptor).use { renderer ->
                                var pending = ""
                                for (n in 0 until doc.numberOfPages) {
                                    ensureActive()
                                    val neighbors = listOf(n - 1, n + 1, n - 2, n + 2)
                                        .filter { it in 0 until doc.numberOfPages }
                                    val text = layout(n).prose(neighbors.map(::layout)).trim()
                                    val pageText = if (text.count(Char::isLetter) >= MIN_EMBEDDED_LETTERS) text
                                    else {
                                        if (ocr == null) {
                                            val engine = TessBaseAPI()
                                            ocr = engine
                                            if (!engine.init(ocrData().absolutePath, "eng+deu"))
                                                throw IOException("Local OCR initialization failed")
                                        }
                                        recognizePage(renderer, n, checkNotNull(ocr))
                                    }
                                    if (n > 0) {
                                        val (prior, current) = joinPageTurn(pending, pageText.trim())
                                        writer.append("Page $n", prior)
                                        pending = current
                                    } else pending = pageText.trim()
                                    progress(n + 1, doc.numberOfPages)
                                }
                                writer.append("Page ${doc.numberOfPages}", pending.replace("\u00ad", ""))
                            }
                        }
                    }
            } finally {
                ocr?.recycle()
            }
            writer.result(name.substringBeforeLast('.'), null, materialize)
        }
}

/** Rasterize just one bounded page and immediately release the bitmap. */
private fun recognizePage(renderer: PdfRenderer, index: Int, engine: TessBaseAPI): String =
    renderer.openPage(index).use { page ->
        val (width, height) = ocrDimensions(page.width, page.height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            engine.setImage(bitmap)
            engine.utF8Text.orEmpty()
        } finally {
            try { engine.clear() } finally { bitmap.recycle() }
        }
    }

private data class ParseTarget(val output: File, val materialize: Boolean)

/**
 * Own the staged file across the IO dispatcher handoff. A prompt cancellation at the
 * return boundary discards the result; until the caller receives it, this method deletes it.
 */
private suspend fun stagedImport(
    directory: File,
    io: CoroutineDispatcher,
    task: suspend CoroutineScope.(File) -> ImportedArticle,
): ImportedArticle {
    var ownedFile: File? = null
    var delivered = false
    try {
        val result = withContext(io) {
            val output = File.createTempFile("book-body-", ".part", directory)
            ownedFile = output
            task(output)
        }
        delivered = true
        return result
    } finally {
        if (!delivered) ownedFile?.delete()
    }
}

/** Extract one page directly, limiting text positions and decoded operators per page.
 * Adapted from Kanti Voice Pdf.kt (Apache-2.0; see docs/third-party/kanti-NOTICE).
 */
private const val MAX_PDF_OPERATORS = 300_000
private const val MAX_PDF_CHARS = 96_000
private const val MAX_PDF_GLYPHS = 80_000
private const val MIN_GLYPH_HEIGHT = 4f
private const val MAX_GLYPH_HEIGHT = 70f

private fun extractPdfLayout(page: PDPage): PdfLayout {
    val glyphs = ArrayList<Glyph>()
    if (page.hasContents()) {
        object : PDFTextStripper() {
            private var chars = 0
            private var operations = 0

            override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
                if (++operations >= MAX_PDF_OPERATORS) throw IOException("PDF page has too many operators")
                super.processOperator(operator, operands)
            }

            init {
                startPage = 0
                endPage = 0
                setShouldSeparateByBeads(false)
            }

            override fun processTextPosition(t: TextPosition) {
                val text = t.unicode ?: return
                chars += text.length
                if (chars > MAX_PDF_CHARS || glyphs.size >= MAX_PDF_GLYPHS)
                    throw IOException("PDF page has too many glyphs")
                if (t.dir == 0f && t.xDirAdj.isFinite() && t.yDirAdj.isFinite())
                    glyphs += Glyph(t.xDirAdj, t.yDirAdj, t.widthDirAdj,
                        t.heightDir.coerceIn(MIN_GLYPH_HEIGHT, MAX_GLYPH_HEIGHT), text)
            }

            override fun writePage() = Unit
        }.processPage(page)
    }
    return PdfLayout(glyphs, page.cropBox.width, page.cropBox.height)
}

/** Scale a positive page size to fit the OCR pixel budget, including extreme aspect ratios. */
internal fun ocrDimensions(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0) { "Invalid PDF page dimensions" }
    val budget = BookImporter.MAX_PIXELS
    // After rounding the short side up to one pixel, the long side alone
    // must still fit within the budget.
    val ratio =
        minOf(
            2.0,
            sqrt(budget.toDouble() / (width.toLong() * height)),
            budget.toDouble() / maxOf(width, height),
        )
    val w = (width * ratio).toInt().coerceAtLeast(1)
    val h = (height * ratio).toInt().coerceIn(1, (budget / w).toInt())
    return w to h
}
