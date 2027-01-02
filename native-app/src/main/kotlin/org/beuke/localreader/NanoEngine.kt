package org.beuke.localreader

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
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
                output.outputStream().use { input.copyTo(it, FILE_BUFFER_BYTES) }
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
            else emitChunks(piece.text, language) { chunk ->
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
@Suppress("TooManyFunctions") // The shared model owner serializes all native inference paths.
class NanoEngine(
    private val context: Context,
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
) : SpeechSynthesizer {
    private companion object {
        const val UNSPOKEN_SAMPLES = 3600
        const val MIN_MODEL_TOKENS = 3
        const val END_PUNCTUATION_TOKEN = 10L
        const val MIN_SYNTHESIS_RATE = 0.5f
        const val MAX_SYNTHESIS_RATE = 2f
    }

    private val scheduler = SynthesisScheduler()
    // Guarded by scheduler, keyed by model language. Only previous native inference is measured;
    // cold model loading or caller/audio backpressure never influence the first-part policy.
    private val firstPartPolicies = SpeechModel.entries.associateWith { FirstPartPolicy() }
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val inference by lazy { NanoInference(env) }
    private val satDelegate = lazy { SatBoundaryEngine(context, env) }
    private val sat by satDelegate
    private val phonemizer by lazy { EspeakPhonemizer(context) }
    private var session: OrtSession? = null
    private var graphPath: String? = null
    private var embedding: VoiceEmbedding? = null
    private var voiceId: String? = null
    private val vocabularies = SpeechModel.entries.associateWith { model ->
        lazy {
            val json = JSONObject(context.assets.open(model.vocabPath).bufferedReader().use { it.readText() })
            json.keys().asSequence().associateWith { json.getInt(it).toLong() }
        }
    }

    /** Stage a bundled model asset into private storage for native inference. */
    private fun assetFile(model: SpeechModel, path: String): File {
        val dir = File(context.cacheDir, "speech-model-${model.tag}-${model.revision}").apply { mkdirs() }
        val target = File(dir, path.substringAfterLast('/'))
        if (target.isFile) return target
        val tmp = File(dir, target.name + ".part")
        try {
            context.assets.open(path).use { input ->
                tmp.outputStream().use { input.copyTo(it, FILE_BUFFER_BYTES) }
            }
            if (!tmp.renameTo(target)) throw IOException("Unable to stage bundled model")
        } finally {
            tmp.delete()
        }
        return target
    }

    /**
     * Reuse the active graph (including across Mini languages), releasing the prior ONNX session
     * before another family or Nano language is opened. All calls hold the shared permit.
     */
    private fun prepare(voice: Voice): Pair<OrtSession, VoiceEmbedding> {
        val selectedGraph = voice.model.graphPath(voice.language)
        if (graphPath != selectedGraph || session == null) {
            session?.close()
            session = null
            embedding = null
            voiceId = null
            graphPath = null
            session = openGraph(voice.model, selectedGraph)
            graphPath = selectedGraph
        }
        if (voiceId != voice.id || embedding == null) {
            embedding = null
            voiceId = null
            embedding = openVoice(voice)
            voiceId = voice.id
        }
        return checkNotNull(session) to checkNotNull(embedding)
    }

    /** A damaged staged graph is removed so a later request can restage the bundled asset. */
    private fun openGraph(model: SpeechModel, path: String): OrtSession {
        val file = try {
            assetFile(model, path)
        } catch (e: IOException) {
            throw IOException("Could not stage ${model.title} offline model", e)
        }
        return try {
            OrtSession.SessionOptions().use { options ->
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                env.createSession(file.absolutePath, options)
            }
        } catch (e: ai.onnxruntime.OrtException) {
            file.delete()
            throw IOException("Could not load ${model.title} offline model; retry or reinstall Lorevelin", e)
        }
    }

    /** A damaged staged voice pack is discarded, just like a damaged staged graph. */
    private fun openVoice(voice: Voice): VoiceEmbedding {
        val file = stageVoicePack(voice)
        return try {
            ZipFile(file).use { zip ->
                val entry = requireNotNull(zip.getEntry("${voice.name.lowercase(Locale.ROOT)}.npy")) {
                    "Voice not present in pack"
                }
                require(entry.size in Npy.FILE_SIZE)
                Npy.read(zip.getInputStream(entry).use { it.readBytes() })
            }
        } catch (e: IOException) {
            throw voicePackError(file, voice, e)
        } catch (e: IllegalArgumentException) {
            throw voicePackError(file, voice, e)
        }
    }

    /** Report missing bundled voice data explicitly without retaining partial files. */
    private fun stageVoicePack(voice: Voice): File = try {
        assetFile(voice.model, voice.model.voicePackPath(voice.language))
    } catch (e: IOException) {
        throw IOException("Could not stage ${voice.model.title} ${voice.language.title} voices", e)
    }

    /** Remove an invalid cached archive so the next request can restage the original. */
    private fun voicePackError(file: File, voice: Voice, cause: Exception): IOException {
        file.delete()
        return IOException(
            "Could not load ${voice.model.title} ${voice.language.title} voices; retry or reinstall Lorevelin", cause,
        )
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
            if (satDelegate.isInitialized()) sat.close()
            val old = session
            if (old != null) {
                session = null
                embedding = null
                voiceId = null
                graphPath = null
                old.close()
                released = true
            }
        }
        released
    }

    /** Request idle neural resources be reclaimed safely before another native model pass. */
    internal fun releaseSentenceMemory() {
        if (satDelegate.isInitialized()) sat.requestMemoryRelease()
    }

    /** Recognition uses another model; safely close the optional classifier before it starts. */
    internal suspend fun releaseSentenceForRecognition() = withContext(cpu) {
        if (satDelegate.isInitialized()) scheduler.withPermit(SynthesisPriority.NORMAL) { sat.close() }
    }

    /** Infer only the requested block, leaving prefetch and system TTS on the same native scheduler. */
    internal suspend fun readerSpeech(block: SatBlock, language: VoiceLanguage): ReaderSpeech = withContext(cpu) {
        val boundaries = sat.boundaries(block.context, scheduler)
        ReaderSpeech(renderSatBlock(block, boundaries, language), boundaries != null)
    }

    /** Synthesize the actual sentences inside one stable bounded storage/playback block. */
    internal suspend fun synthesizeReaderBlock(
        block: SatBlock, voice: Voice, output: WavWriter, pacing: PausePacing, language: VoiceLanguage,
    ): Boolean {
        val speech = readerSpeech(block, language)
        for (part in speech.parts) {
            currentCoroutineContext().ensureActive()
            synthesize(part.text, voice, output, part.pause, pacing)
        }
        return speech.cacheable
    }

    /** Map phonemes to model tokens, preserving the required boundary tokens. */
    internal fun tokens(phonemes: String, model: SpeechModel = SpeechModel.NANO): LongArray {
        val vocabulary = vocabularies.getValue(model).value
        val values =
            phonemes.codePoints().toArray().asSequence().mapNotNull { ch ->
                val key = String(Character.toChars(ch))
                vocabulary[key] ?: if (key == "(" || key == ")") vocabulary[","] else null
            }
        return (listOf(0L) + values.toList() + listOf(END_PUNCTUATION_TOKEN, 0L)).toLongArray()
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
                    firstPartPolicies.getValue(voice.model).limit(voice.language, priority),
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
        val ids = tokens(part, voice.model)
        if (ids.size <= MIN_MODEL_TOKENS) return null
        val (model, style) = prepare(voice)
        val start = System.nanoTime()
        val pcm = inference.run(model, ModelPart(ids, style.row(ids.size - 1), first, rate))
        firstPartPolicies.getValue(voice.model).record(voice.language, System.nanoTime() - start, ids.size)
        return pcm
    }
}

/** A CPU inference operation owns its tensors and returns only copied, validated PCM. */
private class NanoInference(private val env: OrtEnvironment) {
    private companion object {
        const val SAMPLE_LIMIT = PCM_SAMPLE_RATE * 90
    }

    /** Own the input tensor for one forward pass, closing it even when inference fails. */
    fun run(model: OrtSession, part: ModelPart): PcmChunk =
        OnnxTensor.createTensor(env, LongBuffer.wrap(part.ids), longArrayOf(1, part.ids.size.toLong()))
            .use { input -> runStyle(model, input, part) }

    /** Keep native style and rate tensors scoped to the same forward pass. */
    private fun runStyle(model: OrtSession, input: OnnxTensor, part: ModelPart): PcmChunk =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(part.styleRow), longArrayOf(1, STYLE_DIMENSION.toLong()))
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
        require(durations.remaining() in 1..MAX_DURATION_TOKENS) { "Unexpected duration tensor length" }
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
