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
import org.json.JSONException
import org.json.JSONObject

private const val MAX_CLIP_SECONDS = 180L
internal const val MAX_CLIP_PCM_BYTES = PCM_BYTES_PER_SECOND * MAX_CLIP_SECONDS
private const val MAX_CLIP_MS = MAX_CLIP_SECONDS * 1000
private val clipSizes = (WAV_HEADER_BYTES + Short.SIZE_BYTES)..(WAV_HEADER_BYTES + MAX_CLIP_PCM_BYTES)

internal data class PlaybackChunk(
    val index: Int, val file: File, val durationMs: Long, val cacheable: Boolean = true,
)

/** All semantic inputs that determine audio for a cached segment. */
internal data class ResumeSpeech(
    val text: String,
    val pacing: PausePacing = PausePacing.NORMAL,
    val pause: SpeechPause = SpeechPause.after(text),
    val neuralContext: String? = null,
)

/**
 * One bounded, private audio segment survives service/process death so a media-button cold start
 * need not wait for loading an ONNX graph and synthesizing the first audio.
 */
class ResumeClipStore(context: Context) {
    private val dir = File(context.filesDir, "resume-audio-v1")
    private val meta = AtomicFile(File(dir, "clip.json"))

    private data class ClipKey(
        val article: String,
        val voice: String,
        val segment: Int,
        val digest: String,
        val modelRevision: String,
    )

    private data class Clip(val key: ClipKey, val file: File, val durationMs: Long)

    /** Include every semantic rendering input to prevent stale audio reuse. */
    private fun digest(speech: ResumeSpeech): String {
        val fields = listOf("speech-plan-v4", speech.pacing.name, speech.pause.name, speech.text)
        val renderingKey = (fields + listOfNotNull(speech.neuralContext)).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(renderingKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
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
            require(filename == "$uuid.wav")
            val file = File(dir, filename)
            val duration = obj.getLong("durationMs")
            val key = ClipKey(
                obj.getString("article"),
                obj.getString("voice"),
                obj.getInt("segment"),
                obj.getString("digest"),
                // Older clips are valid cold-start sentinels, but cannot match a pinned revision.
                obj.optString("modelRevision"),
            )
            Clip(key, file, duration).takeIf { file.isFile && file.length() in clipSizes && duration in 1..MAX_CLIP_MS }
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** A well-formed clip permits cold playback reconstruction; restore validates its model. */
    @Synchronized fun hasPlayable() = metadata() != null

    /** Copy and sync a bounded audio clip before publishing its metadata atomically. */
    @Synchronized
    internal fun pin(article: String, voice: Voice, speech: ResumeSpeech, chunk: PlaybackChunk) {
        require(chunk.file.length() in clipSizes && chunk.durationMs in 1..MAX_CLIP_MS)
        val key = ClipKey(article, voice.id, chunk.index, digest(speech), voice.model.revision)
        if (metadata()?.key == key) return
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Unable to create resume cache")
        val target = File(dir, "${UUID.randomUUID()}.wav")
        var committed = false
        try {
            copyClip(chunk.file, target)
            val record = JSONObject()
                .put("article", key.article)
                .put("voice", key.voice)
                .put("segment", key.segment)
                .put("digest", key.digest)
                .put("modelRevision", key.modelRevision)
                .put("file", target.name)
                .put("durationMs", chunk.durationMs)
            meta.writeAtomically { it.write(record.toString().toByteArray()) }
            committed = true
        } finally {
            // Preserve the previous metadata and clip on a failed publication.
            if (!committed) target.delete()
        }
        dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".wav") && it != target }
            ?.forEach { it.delete() }
    }

    private fun copyClip(source: File, target: File) {
        val tmp = File(dir, target.name + ".part")
        try {
            source.inputStream().use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out, FILE_BUFFER_BYTES)
                    out.fd.sync()
                }
            }
            if (tmp.length() != source.length() || !tmp.renameTo(target))
                throw IOException("Could not save resume segment")
        } finally {
            tmp.delete()
        }
    }

    /** Restore audio only when article, model revision, voice, segment and rendering inputs match. */
    @Synchronized
    internal fun restore(article: String, voice: Voice, index: Int, speech: ResumeSpeech, destination: File): Long? {
        val key = ClipKey(article, voice.id, index, digest(speech), voice.model.revision)
        val clip = metadata()?.takeIf { it.key == key } ?: return null
        return try {
            clip.file.inputStream().use { input ->
                destination.outputStream().use { input.copyTo(it, FILE_BUFFER_BYTES) }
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
        if (metadata()?.key?.article != article) return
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
