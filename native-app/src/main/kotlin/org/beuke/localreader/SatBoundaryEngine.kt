package org.beuke.localreader

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive


/** Own the upstream native tokenizer. The one analysis scheduler prevents use after close. */
internal class SatTokenizer(model: File) : Closeable {
    private var handle = nativeOpen(model.absolutePath.toByteArray(Charsets.UTF_8)).also { check(it != 0L) }

    /** Map verified XLM-R IDs and original byte ends to the exact Kotlin source offsets. */
    fun encode(text: String): List<SatToken> {
        check(handle != 0L)
        // HF recognizes these literal strings as special tokens, unlike pure SentencePiece.
        require(specialTokens.none(text::contains)) { "Reserved tokenizer marker in source" }
        return satTokens(text, nativeEncode(handle, text.toByteArray(Charsets.UTF_8)))
    }

    override fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0
    }

    private external fun nativeOpen(path: ByteArray): Long
    private external fun nativeEncode(handle: Long, text: ByteArray): IntArray
    private external fun nativeClose(handle: Long)

    private companion object {
        val specialTokens = setOf("<s>", "</s>", "<pad>", "<unk>", "<mask>")
        init { System.loadLibrary("lorevelin_sentencepiece") }
    }
}

/** A successful classification of original UTF-16 boundaries; null explicitly means ICU fallback. */
internal data class ReaderSpeech(val parts: List<ReaderSpeechPart>, val cacheable: Boolean)

/** One lazily loaded, independently reclaimable SaT session; uses the existing ORT environment. */
@Suppress("TooManyFunctions") // Own all native resources and permit-protected lifecycle in one owner.
internal class SatBoundaryEngine(private val context: Context, private val env: OrtEnvironment) : Closeable {
    private var session: OrtSession? = null
    private var tokenizer: SatTokenizer? = null
    private var disabled = false
    private var lastMemoryCheck = -MEMORY_CHECK_MS
    private var memoryAllowed = false

    @Volatile private var pressureRequested = false

    /** Defer pressure cleanup until the same native-call permit is held. */
    fun requestMemoryRelease() { pressureRequested = true }

    /** Short work units release the synthesis permit between overlapping model windows. */
    @Suppress("TooGenericExceptionCaught") // Optional inference must fall back on any recoverable native failure.
    suspend fun boundaries(text: String, scheduler: SynthesisScheduler): Set<Int>? = try {
        scheduler.withActivity { predict(text, scheduler) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        android.util.Log.w("LorevelinSaT", "Unsupported tokenizer input; using ICU", e)
        null
    } catch (e: Exception) {
        scheduler.withPermit(SynthesisPriority.NORMAL) { disable() }
        android.util.Log.w("LorevelinSaT", "Neural sentence detection unavailable; using ICU", e)
        null
    } catch (e: LinkageError) {
        scheduler.withPermit(SynthesisPriority.NORMAL) { disable() }
        android.util.Log.w("LorevelinSaT", "Neural tokenizer unavailable; using ICU", e)
        null
    } catch (e: OutOfMemoryError) {
        // Best effort under native/heap allocation pressure; the caller can still render the ICU block.
        scheduler.withPermit(SynthesisPriority.NORMAL) { disable() }
        android.util.Log.w("LorevelinSaT", "Insufficient neural memory; using ICU", e)
        null
    }

    /** Predict a bounded context with the upstream content-token stride and uniform logit averaging. */
    @Suppress("ReturnCount") // Exit immediately on unavailable model or empty bounded context.
    private suspend fun predict(text: String, scheduler: SynthesisScheduler): Set<Int>? {
        val candidates = satCandidates(text)
        if (candidates.isEmpty()) return emptySet()
        val tokens = scheduler.withPermit(SynthesisPriority.NORMAL) {
            if (!available()) null else activeTokenizer().encode(text)
        } ?: return null
        if (tokens.isEmpty()) return emptySet()
        val sums = FloatArray(tokens.size)
        val counts = IntArray(tokens.size)
        for (window in satWindows(tokens.size)) {
            currentCoroutineContext().ensureActive()
            val logits = scheduler.withPermit(SynthesisPriority.NORMAL) {
                if (!available()) null else forward(tokens.subList(window.first, window.last + 1))
            } ?: return null
            require(logits.size == window.last - window.first + 1)
            window.forEachIndexed { index, token ->
                sums[token] += logits[index]
                counts[token]++
            }
        }
        return satBoundaryScores(text, tokens, sums, counts)
    }

    /** Reclaim after a memory-pressure signal and never compete with an active transcription. */
    private fun available(): Boolean {
        if (pressureRequested) {
            pressureRequested = false
            close()
            return false
        }
        val allowed = !disabled && !context.graph.isTranscribing && enoughMemory()
        if (!allowed) close()
        return allowed
    }

    /** Full process PSS sampling is deliberately amortized while the model is warm. */
    private fun enoughMemory(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastMemoryCheck >= MEMORY_CHECK_MS) {
            val info = ActivityManager.MemoryInfo()
            val manager = context.getSystemService(ActivityManager::class.java)
            manager?.getMemoryInfo(info)
            memoryAllowed = manager != null && !info.lowMemory &&
                info.availMem >= MIN_AVAILABLE_BYTES && Debug.getPss() < MAX_BEFORE_LOAD_PSS_KIB
            lastMemoryCheck = now
        }
        return memoryAllowed
    }

    /** Pin application assets by digest before the native library reads them. */
    private fun asset(name: String, sha: String, size: Long): File {
        val dir = File(context.cacheDir, "sat-qembed4-v1").apply { mkdirs() }
        val target = File(dir, name)
        if (verified(target, sha, size)) return target
        val temporary = File(dir, "$name.part")
        try {
            context.assets.open("sat/$name").use { input ->
                temporary.outputStream().use { output -> input.copyTo(output, FILE_BUFFER_BYTES) }
            }
            if (!verified(temporary, sha, size) || !temporary.renameTo(target))
                throw IOException("Could not stage verified SaT asset")
        } finally { temporary.delete() }
        return target
    }

    private fun verified(file: File, sha: String, size: Long): Boolean {
        if (!file.isFile || file.length() != size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(FILE_BUFFER_BYTES)
            var count = input.read(buffer)
            while (count >= 0) {
                digest.update(buffer, 0, count)
                count = input.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha
    }

    private fun activeTokenizer(): SatTokenizer = tokenizer ?: SatTokenizer(
        asset("sentencepiece.bpe.model", TOKENIZER_SHA, TOKENIZER_BYTES),
    ).also { tokenizer = it }

    /** CPU EP is deliberate: the packed gather graph and FP16 types were verified with CPU ORT. */
    private fun activeSession(): OrtSession {
        session?.let { return it }
        val model = asset("sat-qembed4.onnx", MODEL_SHA, MODEL_BYTES)
        OrtSession.SessionOptions().use { options ->
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            session = env.createSession(model.absolutePath, options)
        }
        if (Debug.getPss() >= MAX_AFTER_LOAD_PSS_KIB) {
            close()
            throw IOException("Not enough memory for optional sentence model")
        }
        return checkNotNull(session)
    }

    /** Use actual FP16 attention_mask/logits. Input IDs include XLM-R BOS 0 and EOS 2. */
    private fun forward(tokens: List<SatToken>): FloatArray {
        val ids = longArrayOf(0) + tokens.map { it.id }.toLongArray() + longArrayOf(2)
        val shape = longArrayOf(1, ids.size.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { input ->
            val mask = ShortArray(ids.size) { FP16_ONE }
            OnnxTensor.createTensor(env, ShortBuffer.wrap(mask), shape, OnnxJavaType.FLOAT16).use { attention ->
                return activeSession().run(mapOf("input_ids" to input, "attention_mask" to attention)).use { result ->
                    val tensor = result.get(0) as OnnxTensor
                    val logits = tensor.floatBuffer
                    check(logits.remaining() == ids.size)
                    FloatArray(ids.size).also(logits::get).copyOfRange(1, ids.lastIndex)
                }
            }
        }
    }

    /** Called under the shared native permit; don't invalidate future ordinary ICU playback. */
    fun disable() {
        disabled = true
        close()
    }

    override fun close() {
        val oldSession = session
        val oldTokenizer = tokenizer
        session = null
        tokenizer = null
        lastMemoryCheck = -MEMORY_CHECK_MS
        pressureRequested = false
        try { oldSession?.close() } finally { oldTokenizer?.close() }
    }

    private companion object {
        const val MODEL_BYTES = 140251617L
        const val TOKENIZER_BYTES = 5069051L
        const val MODEL_SHA = "f24595a85bd56f56a3e3cdffa430c3aaaddaf5d37ffb1adbeec9559a2f8ff870"
        const val TOKENIZER_SHA = "cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865"
        const val MIN_AVAILABLE_BYTES = 512L * 1024L * 1024L
        const val MAX_BEFORE_LOAD_PSS_KIB = 1250000
        const val MAX_AFTER_LOAD_PSS_KIB = 1800000
        const val FP16_ONE: Short = 0x3c00
        const val MEMORY_CHECK_MS = 5000L
    }
}
