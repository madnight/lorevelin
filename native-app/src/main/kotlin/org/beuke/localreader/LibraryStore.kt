package org.beuke.localreader

import android.content.Context
import android.util.AtomicFile
import android.util.JsonReader
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Index metadata; the body lives in a separate file keyed by [id]. [seconds] is an estimate. */
data class Article(
    val id: String,
    val title: String,
    val language: VoiceLanguage,
    val url: String?,
    val seconds: Long,
    val voice: String = "auto",
    val progress: Double = 0.0,
    val complete: Boolean = false,
)

/** Published library snapshot. An empty list is authoritative only after [ready] becomes true. */
data class LibraryState(
    val articles: List<Article> = emptyList(),
    val lastId: String? = null,
    val ready: Boolean = false,
)

/**
 * Process-local owner of the library index and bodies. Share one instance per directory: its mutex
 * is not a file lock.
 */
class LibraryStore(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val resumeClips: ResumeClipStore? = null,
) {
    private val dir = File(context.filesDir, "library-v2")
    private val index = AtomicFile(File(dir, "index.json"))
    private val legacy = AtomicFile(File(context.filesDir, "library.json"))
    private val mutable = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = mutable.asStateFlow()
    private val mutex = Mutex()

    /** Check that a stored identifier uses canonical UUID syntax. */
    private fun validId(id: String) = UUID.fromString(id).toString() == id

    /** Resolve an article body inside private storage after validating its identifier. */
    private fun bodyFile(id: String): File {
        require(validId(id)) { "Invalid article identifier" }
        return File(dir, "$id.txt")
    }

    /** Write the complete UTF-8 payload through Android AtomicFile. */
    private fun write(file: AtomicFile, text: String) {
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(StandardCharsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    /** Encode a library index without embedding article bodies. */
    private fun json(state: LibraryState) =
        JSONObject().apply {
            put("schema", 2)
            put("lastId", state.lastId ?: JSONObject.NULL)
            put(
                "articles",
                JSONArray().apply {
                    for (a in state.articles) put(
                        JSONObject().apply {
                            put("id", a.id)
                            put("title", a.title)
                            put("lang", a.language.tag)
                            put("url", a.url ?: JSONObject.NULL)
                            put("duration", a.seconds)
                            put("voice", a.voice)
                            put("progress", a.progress)
                            put("complete", a.complete)
                        }
                    )
                },
            )
        }

    /** Validate and decode the persisted index and its referenced body files. */
    private fun decode(root: JSONObject): LibraryState {
        require(root.getInt("schema") == 2) { "Unsupported library format" }
        val entries = root.getJSONArray("articles")
        require(entries.length() <= 10000)
        val articles =
            (0 until entries.length()).map { i ->
                val item = entries.getJSONObject(i)
                val id = item.getString("id")
                require(validId(id) && bodyFile(id).isFile) { "Missing article file" }
                Article(
                    id,
                    item.getString("title"),
                    VoiceLanguage.fromTag(item.optString("lang")),
                    item.optString("url").takeIf { !item.isNull("url") && it.isNotBlank() },
                    item.optLong("duration").coerceAtLeast(0),
                    item.optString("voice", "auto"),
                    item.optDouble("progress", 0.0).takeIf(Double::isFinite)?.coerceIn(0.0, 1.0)
                        ?: 0.0,
                    item.optBoolean("complete"),
                )
            }
        require(articles.map(Article::id).distinct().size == articles.size)
        return LibraryState(
            articles,
            root.optString("lastId").takeIf { id -> articles.any { it.id == id } },
            true,
        )
    }

    /**
     * Write the durable index before publishing the corresponding in-memory snapshot. Requires the
     * store lock.
     */
    private fun commit(next: LibraryState) {
        write(index, json(next).toString())
        mutable.value = next
    }

    /**
     * Opens schema 2 or migrates the retained legacy file. Safe to retry after a read or write
     * failure.
     */
    suspend fun initialize() =
        withContext(io) {
            mutex.withLock {
                if (mutable.value.ready) return@withLock
                if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create library")
                if (index.baseFile.exists() || File(index.baseFile.path + ".bak").exists())
                    mutable.value =
                        decode(JSONObject(index.readFully().toString(StandardCharsets.UTF_8)))
                else {
                    val list = mutableListOf<Article>()
                    // Until the index is committed, these files belong only to this attempt.
                    val staged = mutableListOf<AtomicFile>()
                    try {
                        migrateLegacy(list, staged)
                        commit(
                            LibraryState(
                                list,
                                list.firstOrNull { !it.complete && it.progress > 0 }?.id,
                                true,
                            )
                        )
                    } catch (e: Exception) {
                        // Keep the legacy library as the recovery copy for a retry.
                        staged.forEach { it.delete() }
                        throw e
                    }
                }
            }
        }

    /** Streams one legacy body at a time. Register each new file for rollback before writing it. */
    private fun migrateLegacy(list: MutableList<Article>, staged: MutableList<AtomicFile>) {
        if (!legacy.baseFile.exists() && !File(legacy.baseFile.path + ".bak").exists()) return
        legacy.openRead().use { input ->
            require(input.channel.size() <= 64L * 1024 * 1024) {
                "Legacy library exceeds migration limit"
            }
            JsonReader(input.bufferedReader(Charsets.UTF_8)).use { reader ->
                reader.beginArray()
                var slot = 0
                while (reader.hasNext()) {
                    require(++slot <= 10000)
                    val entry = readLegacyEntry(reader)
                    val article = entry.articleAt(slot) ?: continue
                    val body = AtomicFile(bodyFile(article.id))
                    staged.add(body)
                    write(body, entry.text)
                    list.add(article)
                }
                reader.endArray()
            }
        }
    }

    /**
     * Stores a bounded nonblank body, or returns the existing article for the same non-null URL.
     */
    suspend fun add(data: ImportedArticle): Article =
        withContext(io) {
            initialize()
            mutex.withLock {
                require(data.text.isNotBlank() && data.text.length <= ReadingPlan.MAX_TEXT)
                val current = mutable.value
                data.url?.let { url ->
                    current.articles
                        .firstOrNull { it.url == url }
                        ?.let {
                            return@withLock it
                        }
                }
                require(current.articles.size < 10000) { "Library entry limit reached" }
                val total = current.articles.sumOf { bodyFile(it.id).length() }
                require(
                    total + data.text.toByteArray(StandardCharsets.UTF_8).size <= 64L * 1024 * 1024
                ) {
                    "Library storage limit reached"
                }
                val article =
                    Article(
                        UUID.randomUUID().toString(),
                        data.title.trim().ifBlank { data.text.take(70) }.take(512),
                        data.language,
                        data.url,
                        estimatedSeconds(data.text, data.language),
                    )
                write(AtomicFile(bodyFile(article.id)), data.text)
                try {
                    commit(current.copy(articles = listOf(article) + current.articles))
                } catch (e: Exception) {
                    bodyFile(article.id).delete()
                    throw e
                }
                article
            }
        }

    /** Loads one indexed body on the I/O dispatcher; rejects unknown IDs and oversized bodies. */
    suspend fun text(id: String): String =
        withContext(io) {
            initialize()
            mutex.withLock {
                require(state.value.articles.any { it.id == id })
                val f = bodyFile(id)
                if (f.length() > 8L * 1024 * 1024)
                    throw IOException("Article exceeds file size limit")
                f.readText().also { require(it.length <= ReadingPlan.MAX_TEXT) }
            }
        }

    /**
     * Persists progress and optional voice together. [activate] selects the cold-resume target;
     * deleted IDs are ignored.
     */
    suspend fun checkpoint(
        id: String,
        value: Double,
        completed: Boolean = false,
        voice: String? = null,
        activate: Boolean = true,
    ) =
        withContext(io) {
            initialize()
            mutex.withLock {
                val current = mutable.value
                val a = current.articles.firstOrNull { it.id == id } ?: return@withLock
                val p = value.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: a.progress
                val updated =
                    a.copy(
                        progress = if (completed) 1.0 else p,
                        complete = completed,
                        voice = voice ?: a.voice,
                    )
                val last = if (activate) id else current.lastId
                if (updated != a || current.lastId != last)
                    commit(
                        current.copy(
                            articles = current.articles.map { if (it.id == id) updated else it },
                            lastId = last,
                        )
                    )
            }
        }

    /**
     * Removes the index reference before discarding the body and matching resume clip. Missing IDs
     * are harmless.
     */
    suspend fun delete(id: String) =
        withContext(io) {
            initialize()
            mutex.withLock {
                val current = mutable.value
                if (current.articles.none { it.id == id }) return@withLock
                commit(
                    current.copy(
                        articles = current.articles.filterNot { it.id == id },
                        lastId = current.lastId?.takeUnless { it == id },
                    )
                )
                bodyFile(id).delete()
                resumeClips?.clearIf(id)
            }
        }
}
