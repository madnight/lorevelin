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

internal const val MAX_TITLE_LENGTH = 512
internal const val MAX_BODY_BYTES = 8L * 1024 * 1024
private const val FALLBACK_TITLE_LENGTH = 70
private const val MAX_ARTICLES = 10_000
private const val MAX_LIBRARY_BYTES = 64L * 1024 * 1024

internal fun articleTitle(title: String, text: String) =
    title.ifBlank { text.take(FALLBACK_TITLE_LENGTH) }.take(MAX_TITLE_LENGTH)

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
    val sections: List<DocumentSection> = emptyList(),
    val favorite: Boolean = false,
    val miniVoice: String? = null,
) {
    /** Existing Nano-only articles migrate lazily, preserving shared names or the chosen language. */
    fun voiceFor(model: SpeechModel): String = when (model) {
        SpeechModel.NANO -> voice
        SpeechModel.MINI -> miniVoice ?: Voice.resolve(voice, language, model).id
    }
}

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
    private val voiceContext = context.applicationContext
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
                            a.miniVoice?.let { put("miniVoice", it) }
                            put("progress", a.progress)
                            put("complete", a.complete)
                            put("favorite", a.favorite)
                            if (a.sections.isNotEmpty()) put("sections", JSONArray().apply {
                                a.sections.forEach { section ->
                                    put(JSONObject().apply {
                                        put("title", section.title)
                                        put("charStart", section.charStart)
                                        put("charLength", section.charLength)
                                        put("byteStart", section.byteStart)
                                        put("byteLength", section.byteLength)
                                        put("words", section.words)
                                    })
                                }
                            })
                        }
                    )
                },
            )
        }

    /** Validate and decode the persisted index and its referenced body files. */
    private fun decode(root: JSONObject): LibraryState {
        require(root.getInt("schema") == 2) { "Unsupported library format" }
        val entries = root.getJSONArray("articles")
        require(entries.length() <= MAX_ARTICLES)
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
                    decodeSections(item.optJSONArray("sections"), bodyFile(id).length()),
                    item.optBoolean("favorite"),
                    item.optString("miniVoice").takeIf { !item.isNull("miniVoice") && it.isNotBlank() },
                )
            }
        require(articles.map(Article::id).distinct().size == articles.size)
        return LibraryState(
            articles,
            root.optString("lastId").takeIf { id -> articles.any { it.id == id } },
            true,
        )
    }

    /** Validate section boundaries against the stored body, including old schema-2 entries. */
    private fun decodeSections(items: JSONArray?, fileSize: Long): List<DocumentSection> {
        if (items == null) return emptyList()
        require(items.length() <= DocumentWriter.MAX_SECTIONS)
        var previousCharEnd = 0
        var previousByteEnd = 0L
        return (0 until items.length()).map { i ->
            val item = items.getJSONObject(i)
            val section = DocumentSection(item.getString("title"), item.getInt("charStart"),
                item.getInt("charLength"), item.getLong("byteStart"), item.getInt("byteLength"),
                item.optInt("words", 0))
            require(section.charStart in previousCharEnd..ReadingPlan.MAX_TEXT &&
                section.charLength in 1..(ReadingPlan.MAX_TEXT - section.charStart) &&
                section.byteStart in previousByteEnd..fileSize &&
                section.byteLength in 1..(fileSize - section.byteStart).coerceAtMost(MAX_BODY_BYTES).toInt())
            previousCharEnd = section.charStart + section.charLength
            previousByteEnd = section.byteStart + section.byteLength
            section
        }
    }

    /**
     * Write the durable index before publishing the corresponding in-memory snapshot. Requires the
     * store lock.
     */
    private fun commit(next: LibraryState) {
        index.writeAtomically { it.write(json(next).toString().toByteArray()) }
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
                        staged.clear()
                    } finally {
                        // Keep the legacy library as the recovery copy for a retry.
                        staged.forEach { it.delete() }
                    }
                }
            }
        }

    /** Streams one legacy body at a time. Register each new file for rollback before writing it. */
    private fun migrateLegacy(list: MutableList<Article>, staged: MutableList<AtomicFile>) {
        if (!legacy.baseFile.exists() && !File(legacy.baseFile.path + ".bak").exists()) return
        legacy.openRead().use { input ->
            require(input.channel.size() <= MAX_LIBRARY_BYTES) {
                "Legacy library exceeds migration limit"
            }
            JsonReader(input.bufferedReader(Charsets.UTF_8)).use { reader ->
                reader.beginArray()
                var slot = 0
                while (reader.hasNext()) {
                    require(++slot <= MAX_ARTICLES)
                    val entry = readLegacyEntry(reader)
                    val article = entry.articleAt(slot) ?: continue
                    val body = AtomicFile(bodyFile(article.id))
                    staged.add(body)
                    body.writeAtomically { it.write(entry.text.toByteArray()) }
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
                val source = data.stagedBody
                if (source == null) require(data.text.isNotBlank() && data.text.length <= ReadingPlan.MAX_TEXT)
                else require(source.isFile && source.length() in 1..MAX_BODY_BYTES && data.sections.isNotEmpty())
                val current = mutable.value
                data.url?.let { url ->
                    current.articles
                        .firstOrNull { it.url == url }
                        ?.let {
                            return@withLock it
                        }
                }
                require(current.articles.size < MAX_ARTICLES) { "Library entry limit reached" }
                val total = current.articles.sumOf { bodyFile(it.id).length() }
                val inputBytes = source?.length() ?: data.text.toByteArray(StandardCharsets.UTF_8).size.toLong()
                require(total + inputBytes <= MAX_LIBRARY_BYTES) {
                    "Library storage limit reached"
                }
                val article =
                    Article(
                        UUID.randomUUID().toString(),
                        articleTitle(data.title.trim(), data.text),
                        data.language,
                        data.url,
                        data.estimatedDuration ?: estimatedSeconds(data.text, data.language),
                        voice = SystemTtsVoices.default(voiceContext, data.language, SpeechModel.NANO).id,
                        miniVoice = SystemTtsVoices.default(voiceContext, data.language, SpeechModel.MINI).id,
                        sections = data.sections,
                    )
                val body = AtomicFile(bodyFile(article.id))
                body.writeAtomically { output ->
                    if (source == null) output.write(data.text.toByteArray())
                    else source.inputStream().use { it.copyTo(output, FILE_BUFFER_BYTES) }
                }
                var committed = false
                try {
                    commit(current.copy(articles = listOf(article) + current.articles))
                    committed = true
                } finally {
                    if (!committed) body.delete()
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
                if (f.length() > MAX_BODY_BYTES)
                    throw IOException("Article exceeds file size limit")
                f.readText().also { require(it.length <= ReadingPlan.MAX_TEXT) }
            }
        }

    /** Read a single page or chapter from disk without loading the complete article. */
    suspend fun section(id: String, index: Int): String =
        withContext(io) {
            initialize()
            mutex.withLock {
                val article = state.value.articles.first { it.id == id }
                readDocumentSection(bodyFile(id), article.sections[index])
            }
        }

    /**
     * Persists progress and optional voice together. [activate] selects the cold-resume target;
     * deleted IDs are ignored.
     */
    @Suppress("LongParameterList") // Explicit model identity keeps legacy voice and progress writes unambiguous.
    suspend fun checkpoint(
        id: String,
        value: Double,
        completed: Boolean = false,
        voice: String? = null,
        activate: Boolean = true,
        model: SpeechModel = SpeechModel.NANO,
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
                        voice = if (model == SpeechModel.NANO) voice ?: a.voice else a.voice,
                        miniVoice = if (model == SpeechModel.MINI) voice ?: a.miniVoice else a.miniVoice,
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

    /** Change only the favorite flag under the same lock as playback checkpoints. Missing IDs are ignored. */
    suspend fun setFavorite(id: String, favorite: Boolean) =
        withContext(io) {
            initialize()
            mutex.withLock {
                val current = mutable.value
                val article = current.articles.firstOrNull { it.id == id } ?: return@withLock
                if (article.favorite != favorite) {
                    commit(current.copy(articles = current.articles.map {
                        if (it.id == id) it.copy(favorite = favorite) else it
                    }))
                }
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
