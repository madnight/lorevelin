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

    /** Stage the voice frontend once in private storage. Called under the synthesis permit. */
    private fun initialize() {
        if (!initialized) {
            if (!File(dir, "ready").isFile) {
                val target = File(dir, "espeak-ng-data")
                copyTree("espeak-ng-data", target)
                File(dir, "ready").writeText("1.52.0")
            }
            initialized = true
        }
    }

    /** The corresponding bundled eSpeak voice for each model language. */
    private fun voiceName(language: VoiceLanguage) =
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

    private val substitutions =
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

    /** Apply speech-only normalization and return model-compatible phonemes, without audio. */
    internal fun phonemeText(text: String, language: VoiceLanguage): String {
        initialize()
        val voice = voiceName(language)
        val normalized = SpokenText.normalize(text, language).replace('।', '.').replace('॥', '.')
        val out = StringBuilder()
        for (piece in phonemizerPieces(normalized, language)) {
            if (piece.punctuation) out.append(piece.text)
            else emitChunks(piece.text) { chunk ->
                val phonemes = pronounce(chunk, voice)
                if (phonemes.isNotEmpty()) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append(phonemes)
                }
            }
        }
        return out.toString()
    }

    /** Compatibility entry point for bounded phoneme calls. */
    fun phonemize(text: String, language: VoiceLanguage): List<String> =
        phonemeChunks(phonemeText(text, language))

    /** Convert a bounded phrase and apply the existing Nano vocabulary substitutions. */
    private fun pronounce(value: String, voice: String): String {
        var phonemes =
            nativePhonemes(dir.absolutePath.toByteArray(), voice.toByteArray(), value.toByteArray())
                .toString(Charsets.UTF_8)
                .replace(Regex("\\([a-zA-Z-]{2,8}\\)"), "")
        substitutions.forEach { (old, new) -> phonemes = phonemes.replace(old, new) }
        return phonemes.trim()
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

    /** Optional semantic boundary; existing simple/test synthesizers retain their behavior. */
    suspend fun synthesize(text: String, voice: Voice, output: WavWriter, pauseAfter: SpeechPause) =
        synthesize(text, voice, output)

    /** Apply a caller-snapshotted pause preference to one rendered segment. */
    suspend fun synthesize(
        text: String, voice: Voice, output: WavWriter, pauseAfter: SpeechPause, pacing: PausePacing,
    ) = synthesize(text, voice, output, pauseAfter)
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
        const val UNSPOKEN_SAMPLES = 3600
        const val MIN_MODEL_TOKENS = 3
        const val MIN_SYNTHESIS_RATE = 0.5f
        const val MAX_SYNTHESIS_RATE = 2f
    }

    private val scheduler = SynthesisScheduler()
    // Guarded by scheduler, keyed by model language. Only previous native inference is measured;
    // cold model loading or caller/audio backpressure never influence the first-part policy.
    private val firstPartPolicy = FirstPartPolicy()
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val inference by lazy { NanoInference(env) }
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

    /** Keep a multi-segment utterance or transient playback busy across individual PCM calls. */
    internal suspend fun <T> withVoiceActivity(block: suspend () -> T): T = scheduler.withActivity(block)

    /**
     * Opportunistically close the cached model and release its voice embedding on memory pressure.
     * Never wait behind or invalidate active synthesis. Assets and phonemes remain locally staged
     * and the next request reopens the model through [prepare].
     */
    internal suspend fun releaseIdleModel(): Boolean = withContext(cpu) {
        var released = false
        scheduler.tryWithIdlePermit {
            val old = session
            if (old != null) {
                session = null
                embedding = null
                voiceId = null
                lang = null
                old.close()
                released = true
            }
        }
        released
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
        synthesize(text, voice, output, SpeechPause.after(text))

    /** Render a complete reading segment with the actual document-boundary pause. */
    override suspend fun synthesize(
        text: String,
        voice: Voice,
        output: WavWriter,
        pauseAfter: SpeechPause,
    ) = synthesize(text, voice, output, pauseAfter, PausePacing.NORMAL)

    /** Render a segment with the same pause preference used throughout its caller's job. */
    override suspend fun synthesize(
        text: String,
        voice: Voice,
        output: WavWriter,
        pauseAfter: SpeechPause,
        pacing: PausePacing,
    ) =
        synthesizePcm(text, voice, 1f, pauseAfter = pauseAfter, pacing = pacing) { pcm, start, end ->
            output.append(pcm, start, end)
        }

    /**
     * Stream owned PCM slices without holding the native permit during caller IO or backpressure.
     * Each call rechecks the active language, allowing urgent Android TTS between model parts.
     */
    // Keep source, voice and rate separate from the scheduling and document-boundary hints;
    // all existing trailing-lambda callers share this single bounded streaming entry point.
    @Suppress("LongParameterList")
    internal suspend fun synthesizePcm(
        text: String,
        voice: Voice,
        rate: Float,
        priority: SynthesisPriority = SynthesisPriority.NORMAL,
        pauseAfter: SpeechPause = SpeechPause.after(text),
        pacing: PausePacing = PausePacing.NORMAL,
        output: suspend (FloatArray, Int, Int) -> Unit,
    ) = scheduler.withActivity {
        withContext(cpu) {
            require(text.length in 1..ReadingPlan.MAX_SEGMENT_LENGTH)
            require(rate.isFinite() && rate in MIN_SYNTHESIS_RATE..MAX_SYNTHESIS_RATE)
            val parts = scheduler.withPermit(priority) {
                phonemeChunks(
                    phonemizer.phonemeText(text, voice.language),
                    firstPartPolicy.limit(voice.language, priority),
                )
            }
            var previous: SpeechPause? = null
            for (part in parts) {
                ensureActive()
                val pcm = scheduler.withPermit(priority) { infer(voice, rate, part, previous == null) }
                ensureActive()
                if (pcm != null) {
                    previous?.let {
                        val samples = pacing.samples(it.samples)
                        output(FloatArray(samples), 0, samples)
                    }
                    output(pcm.samples, pcm.window.start, pcm.window.end)
                    previous = SpeechPause.after(part)
                }
            }
            // Unrepresentable punctuation must not abort a book; retain a bounded natural pause.
            val pause = pacing.samples(if (previous == null) UNSPOKEN_SAMPLES else pauseAfter.samples)
            ensureActive()
            output(FloatArray(pause), 0, pause)
        }
    }

    /** Generate one bounded part. All model state stays inside the permit, even across languages. */
    private fun infer(voice: Voice, rate: Float, part: String, first: Boolean): PcmChunk? {
        val ids = tokens(part)
        if (ids.size <= MIN_MODEL_TOKENS) return null
        val (model, style) = prepare(voice)
        val start = System.nanoTime()
        val pcm = inference.run(model, ModelPart(ids, style.row(ids.size - 1), first, rate))
        firstPartPolicy.record(voice.language, System.nanoTime() - start, ids.size)
        return pcm
    }
}

/** A CPU inference operation owns its tensors and returns only copied, validated PCM. */
private class NanoInference(private val env: OrtEnvironment) {
    private companion object {
        const val SAMPLE_LIMIT = 24_000 * 90
        const val DURATION_LIMIT = 1024
        const val STYLE_DIMENSION = 256L
    }

    /** Own the input tensor for one forward pass, closing it even when inference fails. */
    fun run(model: OrtSession, part: ModelPart): PcmChunk =
        OnnxTensor.createTensor(env, LongBuffer.wrap(part.ids), longArrayOf(1, part.ids.size.toLong()))
            .use { input -> runStyle(model, input, part) }

    /** Keep native style and rate tensors scoped to the same forward pass. */
    private fun runStyle(model: OrtSession, input: OnnxTensor, part: ModelPart): PcmChunk =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(part.styleRow), longArrayOf(1, STYLE_DIMENSION))
            .use { style ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(part.rate)), longArrayOf(1))
                    .use { speed ->
                        runPart(model, mapOf("input_ids" to input, "style" to style, "speed" to speed), part.first)
                    }
            }

    /** Copy native output before closing the result and all its tensors. */
    private fun runPart(
        model: OrtSession,
        inputs: Map<String, OnnxTensor>,
        first: Boolean,
    ): PcmChunk = model.run(inputs).use { result ->
        val wave = result.get(0) as? OnnxTensor ?: error("Expected PCM tensor")
        val durations = result.get(1) as? OnnxTensor ?: error("Expected token durations")
        copyPcm(wave.floatBuffer, durations.longBuffer, first)
    }

    /** Copy validated native output before the permit is released. Only the copy is faded. */
    private fun copyPcm(wave: FloatBuffer, durations: LongBuffer, first: Boolean): PcmChunk {
        require(wave.remaining() in 1..SAMPLE_LIMIT) { "Unexpected audio segment length" }
        require(durations.remaining() in 1..DURATION_LIMIT) { "Unexpected duration tensor length" }
        val frames = LongArray(durations.remaining()).also { durations.get(it) }
        val samples = FloatArray(wave.remaining()).also { wave.get(it) }
        require(samples.all(Float::isFinite))
        val window = pcmWindow(samples.size, frames, firstPart = first)
        window.fadeEdges(samples)
        return PcmChunk(samples, window)
    }
}

private class ModelPart(
    val ids: LongArray,
    val styleRow: FloatArray,
    val first: Boolean,
    val rate: Float,
)

private class PcmChunk(val samples: FloatArray, val window: PcmWindow)
