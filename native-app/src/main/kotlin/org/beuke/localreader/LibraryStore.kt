package org.beuke.localreader

import android.content.Context
import android.util.AtomicFile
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
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

data class Article(
    val id: String,
    val title: String,
    val language: VoiceLanguage,
    val url: String?,
    val seconds: Long,
    val voice: String = "auto",
    val progress: Double = 0.0,
    val complete: Boolean = false
)
data class LibraryState(val articles: List<Article> = emptyList(), val lastId: String? = null, val ready: Boolean = false)

class LibraryStore(context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val dir = File(context.filesDir, "library-v2")
    private val index = AtomicFile(File(dir, "index.json"))
    private val legacy = AtomicFile(File(context.filesDir,"library.json"))
    private val mutable = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = mutable.asStateFlow()
    private val mutex = Mutex()

    private fun validId(id: String) = UUID.fromString(id).toString() == id
    private fun bodyFile(id: String): File {
        require(validId(id)) { "Invalid article identifier" }
        return File(dir, "$id.txt")
    }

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

    private fun json(state: LibraryState) = JSONObject().apply {
        put("schema",2)
        put("lastId",state.lastId ?: JSONObject.NULL)
        put("articles",JSONArray().apply { for (a in state.articles) put(JSONObject().apply {
            put("id",a.id);put("title",a.title);put("lang",a.language.tag);put("url",a.url ?: JSONObject.NULL)
            put("duration",a.seconds);put("voice",a.voice);put("progress",a.progress);put("complete",a.complete)
        }) })
    }
    private fun decode(root: JSONObject): LibraryState {
        require(root.getInt("schema") == 2) { "Unsupported library format" }
        val entries = root.getJSONArray("articles")
        require(entries.length() <= 10000)
        val articles = (0 until entries.length()).map { i ->
            val item = entries.getJSONObject(i)
            val id = item.getString("id")
            require(validId(id) && bodyFile(id).isFile) { "Missing article file" }
            Article(id,item.getString("title"),VoiceLanguage.fromTag(item.optString("lang")),
                item.optString("url").takeIf { !item.isNull("url") && it.isNotBlank() },item.optLong("duration").coerceAtLeast(0),
                item.optString("voice","auto"),item.optDouble("progress",0.0).takeIf(Double::isFinite)?.coerceIn(0.0,1.0) ?: 0.0,
                item.optBoolean("complete"))
        }
        require(articles.map(Article::id).distinct().size == articles.size)
        return LibraryState(articles,root.optString("lastId").takeIf { id -> articles.any { it.id==id } },true)
    }

    private fun commit(next: LibraryState) {
        write(index,json(next).toString())
        mutable.value = next
    }

    suspend fun initialize() = withContext(io) {
        mutex.withLock {
            if (mutable.value.ready) return@withLock
            if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create library")
            if (index.baseFile.exists() || File(index.baseFile.path+".bak").exists()) mutable.value = decode(JSONObject(index.readFully().toString(StandardCharsets.UTF_8)))
            else {
                val list = mutableListOf<Article>()
                if (legacy.baseFile.exists() || File(legacy.baseFile.path+".bak").exists()) {
                    val data = legacy.readFully()
                    require(data.size <= 64 * 1024 * 1024) { "Legacy library exceeds migration limit" }
                    val entries = JSONArray(data.toString(StandardCharsets.UTF_8))
                    require(entries.length() <= 10000)
                    for (i in 0 until entries.length()) {
                        val item = entries.getJSONObject(i)
                        val text = item.getString("text")
                        if (text.isBlank()) continue
                        require(text.length <= ReadingPlan.MAX_TEXT) { "Legacy article exceeds supported size; original library retained" }
                        val oldTag = item.optString("lang")
                        val lang = if (oldTag.isBlank()) VoiceLanguage.detect(text) else VoiceLanguage.fromTag(oldTag)
                        val complete = item.optBoolean("complete")
                        val explicit = item.optDouble("progressEstimate",Double.NaN)
                        val approximate = if (explicit.isFinite()) explicit else ReadingPlan.create(text,lang).progress(
                            Position(item.optInt("index"),item.optDouble("fraction",0.0)))
                        val id = UUID.randomUUID().toString()
                        write(AtomicFile(bodyFile(id)),text)
                        list += Article(id,item.optString("title").ifBlank { text.take(70) },lang,item.optString("url").takeIf(String::isNotBlank),
                            estimatedSeconds(text,lang),item.optString("voice","auto"),if(complete)1.0 else approximate.coerceIn(0.0,1.0),complete)
                    }
                }
                // Never delete the original library: it is the user's recovery copy.
                commit(LibraryState(list,list.firstOrNull { !it.complete && it.progress > 0 }?.id,true))
            }
        }
    }

    suspend fun add(data: ImportedArticle): Article = withContext(io) {
        initialize()
        mutex.withLock {
            require(data.text.isNotBlank() && data.text.length <= ReadingPlan.MAX_TEXT)
            val current = mutable.value
            data.url?.let { url -> current.articles.firstOrNull { it.url == url }?.let { return@withLock it } }
            require(current.articles.size < 10000) { "Library entry limit reached" }
            val total = current.articles.sumOf { bodyFile(it.id).length() }
            require(total + data.text.toByteArray(StandardCharsets.UTF_8).size <= 64L * 1024 * 1024) { "Library storage limit reached" }
            val article = Article(UUID.randomUUID().toString(),data.title.trim().ifBlank { data.text.take(70) }.take(512),data.language,data.url,estimatedSeconds(data.text,data.language))
            write(AtomicFile(bodyFile(article.id)),data.text)
            try { commit(current.copy(articles = listOf(article)+current.articles,lastId = article.id)) }
            catch (e: Exception) { bodyFile(article.id).delete(); throw e }
            article
        }
    }
    suspend fun text(id: String): String = withContext(io) {
        initialize(); mutex.withLock {
            require(state.value.articles.any { it.id == id })
            val f = bodyFile(id)
            if (f.length() > 8L * 1024 * 1024) throw IOException("Article exceeds file size limit")
            f.readText().also { require(it.length <= ReadingPlan.MAX_TEXT) }
        }
    }
    suspend fun checkpoint(id: String, value: Double, completed: Boolean = false, voice: String? = null) = withContext(io) {
        initialize(); mutex.withLock {
            val current = mutable.value
            val a = current.articles.firstOrNull { it.id==id } ?: return@withLock
            val p = value.takeIf(Double::isFinite)?.coerceIn(0.0,1.0) ?: a.progress
            val updated = a.copy(progress = if(completed)1.0 else p, complete=completed,voice=voice ?: a.voice)
            if (updated != a || current.lastId != id) commit(current.copy(articles=current.articles.map { if(it.id==id)updated else it },lastId=id))
        }
    }
    suspend fun delete(id: String) = withContext(io) {
        initialize(); mutex.withLock {
            val current = mutable.value
            if (current.articles.none { it.id==id }) return@withLock
            commit(current.copy(articles=current.articles.filterNot { it.id==id },lastId=current.lastId?.takeUnless { it==id }))
            bodyFile(id).delete()
        }
    }
}
