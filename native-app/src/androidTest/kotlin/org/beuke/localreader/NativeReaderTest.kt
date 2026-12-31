package org.beuke.localreader

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeReaderTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun nativeNanoAllEightLanguagesOffline() = runBlocking {
        val engine = NanoEngine(context)
        val samples =
            mapOf(
                VoiceLanguage.ENGLISH to "Hello, this is a short test of the reading voice.",
                VoiceLanguage.GERMAN to "Guten Morgen. Dies ist ein Test der deutschen Stimme.",
                VoiceLanguage.SPANISH to "Hola, esta es una prueba de la voz.",
                VoiceLanguage.ITALIAN to "Buongiorno, questa è una prova della voce.",
                VoiceLanguage.PORTUGUESE to "Olá, este é um teste da voz.",
                VoiceLanguage.RUSSIAN to "Доброе утро, это проверка голоса.",
                VoiceLanguage.HINDI to "नमस्ते, यह आवाज का एक परीक्षण है।",
                VoiceLanguage.FRENCH to "Bonjour, ceci est un test de la voix.",
            )
        for ((lang, text) in samples) {
            val file = File.createTempFile("sample", ".wav", context.cacheDir)
            try {
                WavWriter(file).use {
                    engine.synthesize(text, Voice(lang, lang.voices.first()), it)
                }
                assertTrue("${lang.tag}: ${file.length()}", file.length() > 2400)
                val b = file.readBytes()
                val pcm = ByteBuffer.wrap(b, 44, b.size - 44).order(ByteOrder.LITTLE_ENDIAN)
                var max = 0
                while (pcm.remaining() >= 2) max = maxOf(max, kotlin.math.abs(pcm.short.toInt()))
                assertTrue("${lang.tag} non-silent PCM: $max", max > 200)
                android.util.Log.i(
                    "LorevelinKotlinTest",
                    "PASS ${lang.tag} PCM bytes=${file.length()} peak=$max",
                )
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun migrationCheckpointReopenAndDelete() = runBlocking {
        val root = File(context.cacheDir, "test-library-${System.nanoTime()}").apply { mkdirs() }
        val isolated =
            object : ContextWrapper(context) {
                override fun getFilesDir(): File = root
            }
        try {
            File(root, "library.json")
                .writeText(
                    """[{"id":"legacy","title":"Old article","text":"A saved article of adequate length.",
                        "lang":"en","progressEstimate":0.37,"complete":false}]"""
                )
            val store = LibraryStore(isolated)
            store.initialize()
            val old = store.state.value.articles.single()
            assertEquals(.37, old.progress, 0.00001)
            assertEquals("A saved article of adequate length.", store.text(old.id))
            store.checkpoint(old.id, .62)
            val reopened = LibraryStore(isolated)
            reopened.initialize()
            assertEquals(.62, reopened.state.value.articles.single().progress, .00001)
            assertTrue(File(root, "library.json").isFile)
            reopened.delete(old.id)
            assertTrue(reopened.state.value.articles.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    /** Schema-2 entries missing the new field stay readable and retain their resume metadata. */
    @Test
    fun favoriteSurvivesReopenCompletionAndDeletion() = runBlocking {
        val root = File(context.cacheDir, "favorites-test-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        try {
            val store = LibraryStore(isolated)
            val a = store.add(ImportedArticle("Favorite fixture", "A test body.", VoiceLanguage.ENGLISH))
            store.checkpoint(a.id, .62, voice = "auto")
            val index = File(root, "library-v2/index.json")
            val oldJson = org.json.JSONObject(index.readText())
            oldJson.getJSONArray("articles").getJSONObject(0).remove("favorite")
            index.writeText(oldJson.toString())
            val reopened = LibraryStore(isolated)
            reopened.initialize()
            assertFalse(reopened.state.value.articles.single().favorite)
            reopened.setFavorite(a.id, true)
            assertEquals(a.id, reopened.state.value.lastId)
            val updated = reopened.state.value.articles.single()
            assertEquals(a.id, updated.id)
            assertEquals(.62, updated.progress, .00001)
            assertTrue(updated.favorite)
            reopened.checkpoint(a.id, 1.0, completed = true)
            val again = LibraryStore(isolated)
            again.initialize()
            assertTrue(again.state.value.articles.single().favorite)
            assertTrue(again.state.value.articles.single().complete)
            again.setFavorite(a.id, false)
            assertFalse(again.state.value.articles.single().favorite)
            again.setFavorite(a.id, true)
            again.delete(a.id)
            again.setFavorite(a.id, false)
            assertTrue(again.state.value.articles.isEmpty())
            assertNull(again.state.value.lastId)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedMigrationLeavesNoPartialLibraryAndCanRetry() = runBlocking {
        val root = File(context.cacheDir, "migration-retry-${System.nanoTime()}").apply { mkdirs() }
        val isolated =
            object : ContextWrapper(context) {
                override fun getFilesDir(): File = root
            }
        try {
            val legacy = File(root, "library.json")
            val article = """{"title":"First","text":"Some saved text"}"""
            val invalid = "[$article,false]"
            legacy.writeText(invalid)
            val store = LibraryStore(isolated)
            repeat(2) {
                try {
                    store.initialize()
                    fail("Expected invalid legacy entry to fail migration")
                } catch (_: IllegalStateException) {
                    /* false is not an article object */
                }
                assertFalse(store.state.value.ready)
                assertEquals(invalid, legacy.readText())
                assertTrue(File(root, "library-v2").listFiles()?.isEmpty() == true)
            }
            legacy.writeText("[$article]")
            // Simulate process death after writing a body but before publishing the index.
            File(root, "library-v2/${java.util.UUID(0L,1L)}.txt").writeText("partial body")
            store.initialize()
            assertEquals("Some saved text", store.text(store.state.value.articles.single().id))
            assertEquals(1, File(root, "library-v2").listFiles()?.count { it.extension == "txt" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cancellationDoesNotAdmitAnOverlappingImport() = runBlocking {
        val root = File(context.cacheDir, "import-cancel-${System.nanoTime()}").apply { mkdirs() }
        val isolated =
            object : ContextWrapper(context) {
                override fun getFilesDir(): File = root
            }
        val pending = ArrayDeque<Runnable>()
        val io =
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    pending.addLast(block)
                }
            }
        val store = LibraryStore(isolated, io)
        val imports = ImportManager(isolated, store, this)
        val article = ImportedArticle("Sample", "Test text", VoiceLanguage.ENGLISH)
        try {
            imports.text(article)
            yield() // Allow the import to reach the queued IO boundary.
            imports.cancel()
            imports.text(article)
            while (pending.isNotEmpty()) pending.removeFirst().run()
            yield()
            assertEquals(ImportState.Idle, imports.state.value)
            assertTrue(store.state.value.articles.isEmpty())
            imports.text(article)
            while (pending.isNotEmpty()) pending.removeFirst().run()
            yield()
            assertEquals(
                ImportState.Done(store.state.value.articles.single().id),
                imports.state.value,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun realEpubReadingOrder() = runBlocking {
        val f = File.createTempFile("test", ".epub", context.cacheDir)
        try {
            ZipOutputStream(f.outputStream()).use { z ->
                fun add(name: String, data: String) {
                    z.putNextEntry(ZipEntry(name))
                    z.write(data.toByteArray())
                    z.closeEntry()
                }
                add(
                    "META-INF/container.xml",
                    """<container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>""",
                )
                add(
                    "OPS/package.opf",
                    """<package xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <metadata><dc:title>Native book</dc:title><dc:language>en</dc:language></metadata>
                        <manifest><item id="two" href="two.xhtml"/><item id="one" href="one.xhtml"/></manifest>
                        <spine><itemref idref="one"/><itemref idref="two"/></spine>
                    </package>""",
                )
                add(
                    "OPS/two.xhtml",
                    "<html><body><p>Second paragraph comes later.</p></body></html>",
                )
                add(
                    "OPS/one.xhtml",
                    "<html><body><nav>Navigation junk</nav><p>First paragraph comes first.</p></body></html>",
                )
            }
            val a =
                BookImporter(context).parse(f, "Example.epub", "application/epub+zip") { _, _ -> }
            assertTrue(a.text.indexOf("First paragraph") < a.text.indexOf("Second paragraph"))
            assertFalse(a.text.contains("Navigation junk"))
        } finally {
            f.delete()
        }
    }

    @Test
    fun pdfEmbeddedTextAndLocalScannedOcr() = runBlocking {
        val f = File.createTempFile("test", ".pdf", context.cacheDir)
        try {
            val doc = PdfDocument()
            try {
                val p1 = doc.startPage(PdfDocument.PageInfo.Builder(500, 350, 1).create())
                p1.canvas.drawText(
                    "Embedded text begins here and remains intact.",
                    24f,
                    60f,
                    Paint().apply {
                        textSize = 16f
                        color = Color.BLACK
                    },
                )
                doc.finishPage(p1)
                val p2 = doc.startPage(PdfDocument.PageInfo.Builder(500, 350, 2).create())
                val bitmap = Bitmap.createBitmap(1000, 700, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                canvas.drawText(
                    "Scanned page with readable words",
                    35f,
                    100f,
                    Paint().apply {
                        textSize = 42f
                        color = Color.BLACK
                        isAntiAlias = true
                    },
                )
                p2.canvas.drawBitmap(bitmap, null, android.graphics.Rect(0, 0, 500, 350), null)
                bitmap.recycle()
                doc.finishPage(p2)
                f.outputStream().use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            val a = BookImporter(context).parse(f, "Mixed.pdf", "application/pdf") { _, _ -> }
            assertTrue(a.text, a.text.contains("Embedded text begins"))
            assertTrue(a.text, a.text.contains("Scanned page", true))
        } finally {
            f.delete()
        }
    }

    @Test
    fun resumeClipRestoresOnlyExactArticleVoiceAndSegment() {
        val root = File(context.cacheDir, "test-resume-${System.nanoTime()}").apply { mkdirs() }
        val isolated =
            object : ContextWrapper(context) {
                override fun getFilesDir(): File = root
            }
        try {
            val clips = ResumeClipStore(isolated)
            assertFalse(clips.hasPlayable())
            val voice = Voice(VoiceLanguage.GERMAN, "Paul")
            val wav = File(root, "source.wav")
            WavWriter(wav).use { it.append(FloatArray(24000) { .2f }) }
            clips.pin("article", voice, ResumeSpeech("Guten Morgen"), PlaybackChunk(4, wav, 1000))
            assertTrue(clips.hasPlayable())
            val dest = File(root, "restored.wav")
            assertEquals(1000L, clips.restore("article", voice, 4, ResumeSpeech("Guten Morgen"), dest))
            assertArrayEquals(wav.readBytes(), dest.readBytes())
            assertNull(clips.restore("other", voice, 4, ResumeSpeech("Guten Morgen"), dest))
            assertNull(clips.restore(
                "article", Voice(VoiceLanguage.GERMAN, "Anna"), 4, ResumeSpeech("Guten Morgen"), dest,
            ))
            assertNull(clips.restore("article", voice, 5, ResumeSpeech("Guten Morgen"), dest))
            assertNull(clips.restore("article", voice, 4, ResumeSpeech("Different text"), dest))
            clips.clearIf("article")
            assertFalse(clips.hasPlayable())
        } finally {
            root.deleteRecursively()
        }
    }
}
