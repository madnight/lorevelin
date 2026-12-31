package org.beuke.localreader

internal const val ASR_SAMPLE_RATE = 16_000
internal const val ASR_INPUT_CHUNK = 4096
internal const val ASR_MAX_SEGMENT_SAMPLES = ASR_SAMPLE_RATE * 20
internal const val ASR_MAX_AUDIO_SAMPLES = ASR_SAMPLE_RATE.toLong() * 60 * 60 * 4
private const val MIN_INPUT_RATE = 8000
private const val MAX_INPUT_RATE = 192_000

/**
 * Stateful, bounded linear PCM resampler. Integer sample positions keep the interpolation phase
 * continuous across arbitrary decoder buffers. The consumer sees only finite normalized chunks.
 */
internal class PcmResampler(
    private val sourceRate: Int,
    private val emit: suspend (FloatArray) -> Unit,
) {
    private val out = FloatArray(ASR_INPUT_CHUNK)
    private var size = 0
    private var index = 0L
    private var tick = 0L
    private var previous = 0f
    private var finished = false

    init { require(sourceRate in MIN_INPUT_RATE..MAX_INPUT_RATE) }

    /** Consume normalized mono PCM and emit chunks of at most [ASR_INPUT_CHUNK] samples. */
    suspend fun accept(input: FloatArray) {
        check(!finished)
        for (raw in input) {
            val current = raw.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
            val now = index * ASR_SAMPLE_RATE
            while (tick <= now) {
                val fraction = if (index == 0L) 1f else
                    ((tick - now + ASR_SAMPLE_RATE) / ASR_SAMPLE_RATE.toFloat()).coerceIn(0f, 1f)
                push(previous + (current - previous) * fraction)
                tick += sourceRate
            }
            previous = current
            index++
        }
    }

    private suspend fun push(sample: Float) {
        out[size++] = sample
        if (size == out.size) flush()
    }

    private suspend fun flush() {
        if (size > 0) {
            emit(out.copyOf(size))
            size = 0
        }
    }

    /** Emit the final partial output; no synthetic tail audio is added. */
    suspend fun finish() {
        check(!finished)
        finished = true
        flush()
    }
}
