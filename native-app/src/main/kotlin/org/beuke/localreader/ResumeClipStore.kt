package org.beuke.localreader

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/**
 * One bounded, private audio segment survives service/process death so a media-button cold start
 * need not wait for loading an ONNX graph and synthesizing the first audio.
 */
class ResumeClipStore(context: Context) {
    private val dir = File(context.filesDir, "resume-audio-v1")
    private val meta = AtomicFile(File(dir, "clip.json"))
    private val cap = 24_000L * 2 * 180 + 44

    data class Clip(
        val article: String,
        val voice: String,
        val segment: Int,
        val digest: String,
        val file: File,
        val durationMs: Long,
    )

    /** Hash the exact segment text to prevent stale cache reuse. */
    private fun digest(text: String) =
        MessageDigest.getInstance("SHA-256").digest(("speech-plan-v2\u0000" + text).toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    /**
     * Validate cached metadata, safe filename and bounded audio before returning a playable clip.
     */
    private fun metadata(): Clip? {
        if (!meta.baseFile.exists() && !File(meta.baseFile.path + ".bak").exists()) return null
        return try {
            val obj = JSONObject(meta.readFully().toString(Charsets.UTF_8))
            val filename = obj.getString("file")
            val uuid = UUID.fromString(filename.removeSuffix(".wav"))
            if (filename != "$uuid.wav") return null
            val file = File(dir, filename)
            val duration = obj.getLong("durationMs")
            if (!file.isFile || file.length() !in 46..cap || duration !in 1..180_000) return null
            Clip(
                obj.getString("article"),
                obj.getString("voice"),
                obj.getInt("segment"),
                obj.getString("digest"),
                file,
                duration,
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Check whether a valid cached clip can support cold media-button playback. */
    @Synchronized fun hasPlayable() = metadata() != null

    /** Copy and sync a bounded audio clip before publishing its metadata atomically. */
    @Synchronized
    fun pin(article: String, voice: Voice, index: Int, text: String, source: File, duration: Long) {
        require(source.length() in 46..cap && duration in 1..180_000)
        val hash = digest(text)
        val old = metadata()
        if (
            old?.article == article &&
                old.voice == voice.id &&
                old.segment == index &&
                old.digest == hash
        )
            return
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Unable to create resume cache")
        val target = File(dir, "${UUID.randomUUID()}.wav")
        val tmp = File(dir, target.name + ".part")
        try {
            source.inputStream().use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out, 65536)
                    out.fd.sync()
                }
            }
            if (tmp.length() != source.length() || !tmp.renameTo(target))
                throw IOException("Could not save resume segment")
            val out = meta.startWrite()
            try {
                out.write(
                    JSONObject()
                        .put("article", article)
                        .put("voice", voice.id)
                        .put("segment", index)
                        .put("digest", hash)
                        .put("file", target.name)
                        .put("durationMs", duration)
                        .toString()
                        .toByteArray()
                )
                meta.finishWrite(out)
            } catch (e: Exception) {
                meta.failWrite(out)
                throw e
            }
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".wav") && it != target }
                ?.forEach { it.delete() }
        } finally {
            tmp.delete()
        }
    }

    /** Restore audio only when article, voice, segment index and exact text hash match. */
    @Synchronized
    fun restore(article: String, voice: Voice, index: Int, text: String, destination: File): Long? {
        val clip = metadata() ?: return null
        if (
            clip.article != article ||
                clip.voice != voice.id ||
                clip.segment != index ||
                clip.digest != digest(text)
        )
            return null
        return try {
            clip.file.inputStream().use { input ->
                destination.outputStream().use { input.copyTo(it, 65536) }
            }
            clip.durationMs
        } catch (_: IOException) {
            destination.delete()
            null
        }
    }

    /** Remove the cached clip when its article is deleted or reset. */
    @Synchronized
    fun clearIf(article: String) {
        if (metadata()?.article != article) return
        meta.delete()
        dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".wav") || it.name.endsWith(".part")) }
            ?.forEach { it.delete() }
    }
}

/** Media-button entry point for cold playback resumption. */
@UnstableApi
class ReaderMediaButtonReceiver : MediaButtonReceiver() {
    // No remembered clip: do not start an empty foreground playback service.
    /** Allow a media-button foreground launch only if a valid resume clip is available. */
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean =
        context.graph.clips.hasPlayable() && super.shouldStartForegroundService(context, intent)
}
