package org.beuke.localreader

import android.util.Log
import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.yield
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.launch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real, independently published documents; the production parser runs without network access. */
@RunWith(AndroidJUnit4::class)
class RealDocumentImportTest {
    private companion object {
        const val MOBY_MIN_CHARS = 950_000
        const val ALICE_MIN_CHARS = 100_000
        const val FAUST_MIN_CHARS = 85_000
        const val PAPER_MIN_CHARS = 25_000
        const val GETTYSBURG_MIN_CHARS = 900
        const val MOBY_PAGES = 599
        const val PAPER_PAGES = 20
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** The complete 1851 novel, not an excerpt or a table of contents. */
    @Test
    fun mobyDickEpub(): Unit = runBlocking {
        val article = extract("moby-dick.epub", MOBY_MIN_CHARS)
        assertTrue(article.title.contains("Moby", ignoreCase = true))
        assertEquals(VoiceLanguage.ENGLISH, article.language)
        assertMobyDick(article.text)
        assertTrue(article.sections.size > 30)
        assertTrue(article.sections.all { it.charLength <= DocumentWriter.MAX_SECTION_CHARS })
    }

    /** The production parser hands off a disk body, with independent sections after reopen. */
    @Test
    fun stagedBookPersistsSections(): Unit = runBlocking {
        val root = File(context.cacheDir, "staged-book-test-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
            override fun getCacheDir(): File = root
        }
        val source = File(root, "alice.epub")
        try {
            instrumentation.context.assets.open("documents/alice.epub").use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            val imported = BookImporter(isolated).parseStaged(source, "alice.epub", "") { _, _ -> }
            val staged = checkNotNull(imported.stagedBody)
            assertEquals("", imported.text)
            assertTrue(staged.length() >= ALICE_MIN_CHARS)
            val original = staged.readText()
            val store = LibraryStore(isolated)
            val saved = try { store.add(imported) } finally { staged.delete() }
            val reopened = LibraryStore(isolated)
            reopened.initialize()
            assertEquals(saved.sections, reopened.state.value.articles.single().sections)
            assertEquals(original, reopened.text(saved.id))
            for ((index, section) in saved.sections.withIndex()) {
                assertEquals(original.substring(section.charStart, section.charStart + section.charLength),
                    reopened.section(saved.id, index))
            }
            reopened.delete(saved.id)
            assertTrue(reopened.state.value.articles.isEmpty())
        } finally { root.deleteRecursively() }
    }

    /** Cancel at the final import callback: no unclaimed staged body may survive. */
    @Test
    fun cancelledStagingLeavesNoBody(): Unit = runBlocking {
        val root = File(context.cacheDir, "cancel-stage-test-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getCacheDir(): File = root
        }
        val source = File(root, "sample.txt").apply { writeText("Some useful reading text.") }
        try {
            val pending = ArrayDeque<Runnable>()
            val io = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
            }
            val job = launch {
                BookImporter(isolated, io).parseStaged(source, "sample.txt", "text/plain") { _, _ -> }
            }
            yield()
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertTrue(root.listFiles().orEmpty().any { it.name.startsWith("book-body-") })
            job.cancel() // IO finished, but caller has not received its staged result.
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(root.listFiles().orEmpty().none { it.name.startsWith("book-body-") })
        } finally { root.deleteRecursively() }
    }

    /** EPUB 2 with illustrations and a different chapter structure. */
    @Test
    fun aliceEpub(): Unit = runBlocking {
        val article = extract("alice.epub", ALICE_MIN_CHARS)
        assertTrue(article.title.contains("Alice", ignoreCase = true))
        assertEquals(VoiceLanguage.ENGLISH, article.language)
        assertOrdered(
            article.text,
            "Alice was beginning to get very tired",
            "Why is a raven like a writing-desk",
            "nothing but a pack of cards",
        )
    }

    /** Original German first edition, including diacritics and verse in reading order. */
    @Test
    fun faustEpub(): Unit = runBlocking {
        val article = extract("faust.epub", FAUST_MIN_CHARS)
        assertTrue(article.title.contains("Faust", ignoreCase = true))
        assertEquals(VoiceLanguage.GERMAN, article.language)
        assertOrdered(
            article.text,
            "Habe nun, ach! Philosophie",
            "Mein schönes Fräulein, darf ich wagen",
            "Ist gerettet",
        )
    }

    /** Independently typeset, full-length PDF, with 599 pages including front matter. */
    @Test
    fun mobyDickPdf(): Unit = runBlocking {
        val article = extract("moby-dick.pdf", MOBY_MIN_CHARS, MOBY_PAGES)
        assertMobyDick(article.text)
    }

    /** Versioned arXiv paper tests sentence continuity across columns, not only headings. */
    @Test
    fun scientificPdf(): Unit = runBlocking {
        val article = extract("quantum-interferometry.pdf", PAPER_MIN_CHARS, PAPER_PAGES)
        assertOrdered(
            article.text,
            "Quantum interferometry in external gravitational fields",
            "A central question in current theoretical physics is how quantum theory",
            "There are multiple approaches to formulating a quantum theory of gravity",
            "experiments showed that neutrons in spatial superpositions exhibit measurable phase shifts",
            "The aim of this paper",
        )
    }

    /** Historical scan with an existing OCR layer; preserve prose in publication order. */
    @Test
    fun gettysburgPdf(): Unit = runBlocking {
        val article = extract("gettysburg.pdf", GETTYSBURG_MIN_CHARS, 1)
        assertOrdered(
            article.text,
            "Four score and seven years ago",
            "we cannot dedicate",
            "a new birth of freedom",
        )
    }

    /** Verify early, middle and final narrative content in both editions. */
    private fun assertMobyDick(text: String) {
        assertOrdered(
            text,
            "Call me Ishmael",
            "It was the whiteness of the whale that above all things appalled me",
            "another orphan",
        )
    }

    /** Copy one test-only asset, parse it using real Android code, and check full progress. */
    private suspend fun extract(
        name: String,
        minimumChars: Int,
        expectedPages: Int? = null,
    ): ImportedArticle {
        val file = File.createTempFile("document-", ".fixture", context.cacheDir)
        try {
            instrumentation.context.assets.open("documents/$name").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            var completed = 0
            var total = 0
            val result = BookImporter(context).parse(file, name, "") { current, count ->
                assertEquals("$name progress sequence", completed + 1, current)
                if (total != 0) assertEquals("$name total changed", total, count)
                assertTrue("$name progress exceeds total", current <= count)
                completed = current
                total = count
            }
            assertTrue("$name no progress", total > 0)
            assertEquals("$name incomplete", total, completed)
            if (expectedPages != null) assertEquals("$name number of pages", expectedPages, total)
            assertTrue("$name only ${result.text.length} characters", result.text.length >= minimumChars)
            Log.i(
                "LorevelinKotlinTest",
                "DOCUMENT $name: ${result.text.length} characters, $total sections/pages",
            )
            return result
        } finally {
            file.delete()
        }
    }

    /** Ignore typography and whitespace, but require whole phrases in the correct order. */
    private fun assertOrdered(text: String, vararg phrases: String) {
        val normalized = normalize(text)
        var offset = 0
        for (phrase in phrases) {
            val expected = normalize(phrase)
            val position = normalized.indexOf(expected, offset)
            assertTrue("Missing or out-of-order phrase: $phrase", position >= 0)
            offset = position + expected.length
        }
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
}
