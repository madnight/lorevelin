package org.beuke.localreader

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Asset paths shared by the speech detector and recognizer; nothing is fetched over a network. */
internal data class AsrModelFiles(val encoder: String, val decoder: String, val tokens: String, val vad: String)

/** Lazily stage signed, packaged model data using bounded I/O; no complete model enters the Java heap. */
internal object AsrAssets {
    private val files = listOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt", "silero_vad.onnx")
    private const val COPY_BUFFER_BYTES = 65536

    /** Serialize staging across activities and tests; incomplete files are never used. */
    @Synchronized fun prepare(context: Context): AsrModelFiles {
        val dir = File(context.cacheDir, "asr-whisper-tiny-v1").apply { mkdirs() }
        val json = context.assets.open("stt/manifest.json").bufferedReader().use { JSONObject(it.readText()) }
        val paths = files.associateWith { name ->
            val metadata = json.getJSONObject(name)
            val length = metadata.getLong("size")
            val sha = metadata.getString("sha256")
            val target = File(dir, name)
            if (!valid(target, length, sha)) stage(context, target, length, sha)
            target.absolutePath
        }
        return AsrModelFiles(paths.getValue("tiny-encoder.int8.onnx"), paths.getValue("tiny-decoder.int8.onnx"),
            paths.getValue("tiny-tokens.txt"), paths.getValue("silero_vad.onnx"))
    }

    /** Validate even retained files before passing them to native ONNX model parsing. */
    private fun valid(file: File, length: Long, sha: String): Boolean {
        if (!file.isFile || file.length() != length) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha
    }

    private fun stage(context: Context, target: File, length: Long, sha: String) {
        val partial = File(target.parentFile, target.name + ".part")
        try {
            context.assets.open("stt/${target.name}").use { input ->
                partial.outputStream().use { output -> input.copyTo(output) }
            }
            if (!valid(partial, length, sha) || !partial.renameTo(target))
                throw IOException("Unable to stage offline recognition model")
        } finally {
            partial.delete()
        }
    }
}

/** One local recognition session. All JNI handles are used sequentially and closed by one owner. */
internal class OfflineAsr private constructor(
    private val recognizer: OfflineRecognizer,
    private val vad: Vad,
) : Closeable {
    private var closed = false
    private var finished = false
    private var acceptedSamples = 0L

    /** Feed finite, mono 16 kHz PCM in bounded pieces; emit finalized speech segments as they arrive. */
    suspend fun accept(samples: FloatArray, emit: suspend (String) -> Unit) {
        check(!closed && !finished)
        require(samples.size <= ASR_INPUT_CHUNK && samples.all(Float::isFinite))
        acceptedSamples += samples.size
        require(acceptedSamples <= ASR_MAX_AUDIO_SAMPLES) { "Audio exceeds four-hour limit" }
        currentCoroutineContext().ensureActive()
        if (samples.isNotEmpty()) vad.acceptWaveform(samples)
        drain(emit)
    }

    /** Flush speech at the very end, including an utterance followed immediately by Stop. */
    suspend fun finish(emit: suspend (String) -> Unit) {
        check(!closed && !finished)
        finished = true
        currentCoroutineContext().ensureActive()
        vad.flush()
        drain(emit)
    }

    private suspend fun drain(emit: suspend (String) -> Unit) {
        while (!vad.empty()) {
            currentCoroutineContext().ensureActive()
            val speech = vad.front().samples
            vad.pop()
            var offset = 0
            while (offset < speech.size) {
                val end = minOf(speech.size, offset + ASR_MAX_SEGMENT_SAMPLES)
                val text = recognize(speech.copyOfRange(offset, end))
                currentCoroutineContext().ensureActive()
                if (text.isNotBlank()) emit(text)
                offset = end
            }
        }
    }

    /** Decode one bounded segment and release the stream even if decoding fails. */
    private fun recognize(samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, ASR_SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { vad.release() } finally { recognizer.release() }
    }

    companion object {
        private const val VAD_SILENCE = 0.6f
        private const val VAD_SPEECH = 0.25f
        private const val VAD_MAX_SPEECH = 15f

        /** Open lazily on the background worker and release partially constructed sessions on error. */
        fun open(context: Context, language: VoiceLanguage?): OfflineAsr {
            val files = AsrAssets.prepare(context)
            val config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = files.encoder, decoder = files.decoder, language = language?.tag.orEmpty(),
                    task = "transcribe",
                ), tokens = files.tokens, modelType = "whisper", numThreads = 2, provider = "cpu",
            ))
            val recognizer = OfflineRecognizer(config = config)
            var opened = false
            return try {
                val vad = Vad(config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
                    model = files.vad, minSilenceDuration = VAD_SILENCE, minSpeechDuration = VAD_SPEECH,
                    maxSpeechDuration = VAD_MAX_SPEECH,
                ), sampleRate = ASR_SAMPLE_RATE))
                OfflineAsr(recognizer, vad).also { opened = true }
            } finally {
                if (!opened) recognizer.release()
            }
        }
    }
}
