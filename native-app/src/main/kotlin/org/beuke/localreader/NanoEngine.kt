package org.beuke.localreader

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.min
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Stages bundled eSpeak data and converts bounded text into model-sized phoneme chunks. Used under
 * the engine lock.
 */
class EspeakPhonemizer(private val context: Context) {
    companion object {
        init {
            System.loadLibrary("lorevelin_espeak")
        }
    }

    /** Invoke the native eSpeak frontend using UTF-8 data and a bundled voice identifier. */
    private external fun nativePhonemes(
        path: ByteArray,
        voice: ByteArray,
        text: ByteArray,
    ): ByteArray

    private var initialized = false
    private val dir = File(context.filesDir, "phonemes-1.52.0")

    /** Copy a bundled asset subtree into private application storage. */
    private fun copyTree(asset: String, output: File) {
        val children = context.assets.list(asset).orEmpty()
        if (children.isEmpty()) {
            output.parentFile?.mkdirs()
            context.assets.open(asset).use { input ->
                output.outputStream().use { input.copyTo(it, 65536) }
            }
        } else children.forEach { child -> copyTree("$asset/$child", File(output, child)) }
    }

    /** Normalize eSpeak output and split it into bounded model-compatible phoneme chunks. */
    fun phonemize(text: String, language: VoiceLanguage): List<String> {
        if (!initialized) {
            if (!File(dir, "ready").isFile) {
                val target = File(dir, "espeak-ng-data")
                copyTree("espeak-ng-data", target)
                File(dir, "ready").writeText("1.52.0")
            }
            initialized = true
        }
        val voice =
            when (language) {
                VoiceLanguage.ENGLISH -> "gmw/en-US"
                VoiceLanguage.GERMAN -> "gmw/de"
                VoiceLanguage.SPANISH -> "roa/es"
                VoiceLanguage.ITALIAN -> "roa/it"
                VoiceLanguage.PORTUGUESE -> "roa/pt-BR"
                VoiceLanguage.RUSSIAN -> "zle/ru"
                VoiceLanguage.HINDI -> "inc/hi"
                VoiceLanguage.FRENCH -> "roa/fr"
            }
        val substitutions =
            linkedMapOf(
                "a^ɪ" to "I",
                "a^ʊ" to "W",
                "d^z" to "ʣ",
                "d^ʒ" to "ʤ",
                "e^ɪ" to "A",
                "o^ʊ" to "O",
                "s^s" to "S",
                "t^s" to "ʦ",
                "t^ʃ" to "ʧ",
                "ɔ^ɪ" to "Y",
                "ə^ʊ" to "Q",
                "^" to "",
                "-" to "",
                "\u032a" to "",
                "\u0329" to "",
                "\u030d" to "",
                "\u032f" to "",
                "ɭ" to "l",
                "ɫ" to "l",
                "ɵ" to "ø",
                "ε" to "ɛ",
                "{" to "",
                "}" to "",
                "[" to "",
                "]" to "",
                "¿" to "",
                "¡" to "",
                "\u202f" to " ",
            )
        val normalized = text.replace('।', '.').replace('॥', '.')
        val pieces = Regex("[^.!?;:,…]+|[.!?;:,…]+").findAll(normalized)
        val out = StringBuilder()
        for (piece in pieces) {
            val value = piece.value.trim()
            if (value.isBlank()) continue
            if (value.all { it in ".!?;:,…" }) {
                out.append(value)
                continue
            }
            var phonemes =
                nativePhonemes(
                        dir.absolutePath.toByteArray(),
                        voice.toByteArray(),
                        value.toByteArray(),
                    )
                    .toString(Charsets.UTF_8)
                    .replace(Regex("\\([a-zA-Z-]{2,8}\\)"), "")
            substitutions.forEach { (old, new) -> phonemes = phonemes.replace(old, new) }
            if (out.isNotEmpty()) out.append(' ')
            out.append(phonemes.trim())
        }
        val words = Regex("\\S+").findAll(out).map { it.value }
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (word in words) {
            if (current.length + word.length + 1 > 160 && current.isNotEmpty()) {
                chunks.add(current.toString())
                current.setLength(0)
            }
            if (word.length > 160) {
                if (current.isNotEmpty()) {
                    chunks.add(current.toString())
                    current.setLength(0)
                }
                chunks.addAll(word.chunked(160))
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(word)
            }
        }
        if (current.isNotEmpty()) chunks.add(current.toString())
        return chunks
    }
}

/**
 * Row-major 256-float style vectors. Inference receives a copy so it cannot modify the cached
 * embedding.
 */
internal data class VoiceEmbedding(val rows: Int, val values: FloatArray) {
    /** Return the voice embedding associated with the bounded token count. */
    fun row(tokens: Int) =
        values.copyOfRange(min(tokens, rows - 1) * 256, (min(tokens, rows - 1) + 1) * 256)
}

/** Decoder for the finite, two-dimensional float16/float32 subset used by bundled speaker packs. */
internal object Npy {
    /** Decode an IEEE 754 binary16 value as a Float. */
    private fun half(bits: Int): Float {
        val sign = if (bits and 0x8000 != 0) -1 else 1
        val exp = (bits ushr 10) and 31
        val f = bits and 1023
        return when (exp) {
            0 -> (sign * Math.scalb(f.toDouble(), -24)).toFloat()
            31 -> if (f == 0) sign * Float.POSITIVE_INFINITY else Float.NaN
            else -> (sign * Math.scalb(1.0 + f / 1024.0, exp - 15)).toFloat()
        }
    }

    /** Validate a bounded NumPy array header and decode finite voice embeddings. */
    fun read(bytes: ByteArray): VoiceEmbedding {
        require(bytes.size in 10..4_000_000)
        require(
            bytes[0].toInt() and 255 == 0x93 &&
                bytes.copyOfRange(1, 6).toString(Charsets.US_ASCII) == "NUMPY"
        )
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val major = bytes[6].toInt()
        require(major in 1..3)
        val start = if (major == 1) 10 else 12
        val len = if (major == 1) b.getShort(8).toInt() and 65535 else b.getInt(8)
        require(len in 1..4096 && start + len < bytes.size)
        val header = bytes.copyOfRange(start, start + len).toString(Charsets.US_ASCII)
        require("'fortran_order': False" in header)
        val shape =
            Regex("\\(([^)]*)\\)").find(header)?.groupValues?.get(1)?.split(',')?.mapNotNull {
                it.trim().toIntOrNull()
            } ?: error("Missing NPY shape")
        require(shape.size == 2 && shape[0] in 1..4096 && shape[1] == 256)
        val rows = shape[0]
        val floats = FloatArray(rows * 256)
        val isHalf = header.contains("<f2") || header.contains(">f2")
        require(isHalf || header.contains("<f4") || header.contains(">f4"))
        b.order(if (header.contains(">f")) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        b.position(start + len)
        require(b.remaining() == floats.size * (if (isHalf) 2 else 4))
        for (i in floats.indices) floats[i] =
            if (isHalf) half(b.short.toInt() and 65535) else b.float
        require(floats.all(Float::isFinite))
        return VoiceEmbedding(rows, floats)
    }
}

/**
 * Produces offline PCM. The caller owns [WavWriter] and remains responsible for closing it on
 * failure.
 */
interface SpeechSynthesizer {
    /**
     * Append a single nonempty reading segment. Cancellation is cooperative between native calls.
     */
    suspend fun synthesize(text: String, voice: Voice, output: WavWriter)
}

/**
 * Serializes playback and export inference around one cached language session and one speaker
 * embedding.
 */
class NanoEngine(
    private val context: Context,
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
) : SpeechSynthesizer {
    private companion object {
        const val PART_PADDING_SAMPLES = 3600
        const val STYLE_DIMENSION = 256L
        const val MIN_SYNTHESIS_RATE = 0.5f
        const val MAX_SYNTHESIS_RATE = 2f
    }

    private val mutex = Mutex()
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val phonemizer by lazy { EspeakPhonemizer(context) }
    private var session: OrtSession? = null
    private var lang: VoiceLanguage? = null
    private var embedding: VoiceEmbedding? = null
    private var voiceId: String? = null
    private val vocabulary by lazy {
        val json =
            JSONObject(
                context.assets.open("nano/model/vocab.json").bufferedReader().use { it.readText() }
            )
        json.keys().asSequence().associateWith { json.getInt(it).toLong() }
    }

    /** Stage a bundled model asset into private storage for native inference. */
    private fun assetFile(path: String): File {
        val dir = File(context.cacheDir, "nano-models-v2").apply { mkdirs() }
        val target = File(dir, path.substringAfterLast('/'))
        if (!target.isFile) {
            val tmp = File(dir, target.name + ".part")
            context.assets.open(path).use { input ->
                tmp.outputStream().use { input.copyTo(it, 65536) }
            }
            if (!tmp.renameTo(target)) throw IOException("Unable to stage bundled model")
        }
        return target
    }

    /**
     * Reuse the active model session and voice embedding, closing the old session on language
     * changes.
     */
    private fun prepare(voice: Voice): Pair<OrtSession, VoiceEmbedding> {
        if (lang != voice.language || session == null) {
            session?.close()
            session = null
            embedding = null
            voiceId = null
            lang = null
            val file = assetFile("nano/model/kitten_tts_2_nano_${voice.language.tag}_int4.onnx")
            OrtSession.SessionOptions().use { options ->
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                session = env.createSession(file.absolutePath, options)
            }
            lang = voice.language
        }
        if (voiceId != voice.id || embedding == null) {
            val file = assetFile("nano/model/voices_${voice.language.tag}.npz")
            ZipFile(file).use { zip ->
                val entry =
                    zip.getEntry("${voice.name.lowercase(Locale.ROOT)}.npy")
                        ?: throw IOException("Voice not present in pack")
                require(entry.size in 10..4_000_000)
                embedding = Npy.read(zip.getInputStream(entry).use { it.readBytes() })
            }
            voiceId = voice.id
        }
        return checkNotNull(session) to checkNotNull(embedding)
    }

    /** Map phonemes to model tokens, preserving the required boundary tokens. */
    internal fun tokens(phonemes: String): LongArray {
        val values =
            phonemes.codePoints().toArray().asSequence().mapNotNull { ch ->
                val key = String(Character.toChars(ch))
                vocabulary[key] ?: if (key == "(" || key == ")") vocabulary[","] else null
            }
        return (listOf(0L) + values.toList() + listOf(10L, 0L)).toLongArray()
    }

    /**
     * Generate bounded offline speech for one text segment and stream PCM to the caller-owned WAV
     * writer.
     */
    override suspend fun synthesize(text: String, voice: Voice, output: WavWriter) =
        synthesizePcm(text, voice, 1f) { pcm, start, end -> output.append(pcm, start, end) }

    /** Stream raw audio to a caller without retaining or saving the complete utterance. */
    internal suspend fun synthesizePcm(
        text: String,
        voice: Voice,
        rate: Float,
        output: suspend (FloatArray, Int, Int) -> Unit,
    ) = withContext(cpu) {
        mutex.withLock {
            require(text.length in 1..ReadingPlan.MAX_SEGMENT_LENGTH)
            require(rate.isFinite() && rate in MIN_SYNTHESIS_RATE..MAX_SYNTHESIS_RATE)
            val (model, style) = prepare(voice)
            val phonemes = phonemizer.phonemize(text, voice.language)
            var emitted = false
            for ((i, part) in phonemes.withIndex()) {
                ensureActive()
                val ids = tokens(part)
                if (ids.size <= 3) continue
                appendPart(model, ModelPart(ids, style.row(ids.size - 1), i, rate), output)
                emitted = true
            }
            // Unrepresentable punctuation must not abort a book.
            if (!emitted) output(FloatArray(PART_PADDING_SAMPLES), 0, PART_PADDING_SAMPLES)
        }
    }

    /**
     * Owns all native tensors for one forward pass; close each even if decoding or writing PCM
     * fails.
     */
    private suspend fun appendPart(
        model: OrtSession,
        part: ModelPart,
        output: suspend (FloatArray, Int, Int) -> Unit,
    ) {
        OnnxTensor.createTensor(env, LongBuffer.wrap(part.ids), longArrayOf(1, part.ids.size.toLong()))
            .use { input ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(part.styleRow), longArrayOf(1, STYLE_DIMENSION))
                    .use { style ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(part.rate)), longArrayOf(1))
                            .use { speed ->
                                runPart(model, mapOf("input_ids" to input, "style" to style, "speed" to speed),
                                    part.index, output)
                            }
                    }
            }
    }

    /** Consume native output before closing the result and all its tensors. */
    private suspend fun runPart(
        model: OrtSession,
        inputs: Map<String, OnnxTensor>,
        index: Int,
        output: suspend (FloatArray, Int, Int) -> Unit,
    ) {
        model.run(inputs).use { result ->
            val wave = result.get(0) as? OnnxTensor ?: error("Expected PCM tensor")
            val durations = result.get(1) as? OnnxTensor ?: error("Expected token durations")
            appendPcm(wave.floatBuffer, durations.longBuffer, index, output)
        }
    }

    private class ModelPart(
        val ids: LongArray,
        val styleRow: FloatArray,
        val index: Int,
        val rate: Float,
    )

    /**
     * Copy validated native output before the inference result is closed. Only the copy is faded.
     */
    private suspend fun appendPcm(
        wave: FloatBuffer,
        durations: LongBuffer,
        index: Int,
        output: suspend (FloatArray, Int, Int) -> Unit,
    ) {
        require(wave.remaining() in 1..(24_000 * 90)) { "Unexpected audio segment length" }
        require(durations.remaining() in 1..1024) { "Unexpected duration tensor length" }
        val frames = LongArray(durations.remaining()).also { durations.get(it) }
        val samples = FloatArray(wave.remaining()).also { wave.get(it) }
        require(samples.all(Float::isFinite))
        val window = pcmWindow(samples.size, frames, firstPart = index == 0)
        window.fadeEdges(samples)
        if (index > 0) output(FloatArray(PART_PADDING_SAMPLES), 0, PART_PADDING_SAMPLES)
        output(samples, window.start, window.end)
    }
}
