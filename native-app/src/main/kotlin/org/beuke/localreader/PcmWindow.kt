package org.beuke.localreader

internal const val PCM_SAMPLE_RATE = 24_000
internal const val PCM_BYTES_PER_SECOND = PCM_SAMPLE_RATE * Short.SIZE_BYTES
internal const val MAX_DURATION_TOKENS = 1024
private const val MAX_FRAMES_PER_TOKEN = 10_000
private const val MAX_FADE_SAMPLES = 120
private const val FADE_LENGTH_DIVISOR = 8

/** Map both endpoints of the normalized signal to the full signed 16-bit range. */
internal fun Float.toPcm16(): Short {
    val sample = coerceIn(-1f, 1f)
    val scale = if (sample < 0) -Short.MIN_VALUE else Short.MAX_VALUE.toInt()
    return (sample * scale).toInt().toShort()
}

/** Half-open sample interval after trimming model boundary padding. Never empty. */
internal data class PcmWindow(val start: Int, val end: Int) {
    init {
        require(start >= 0 && end > start)
    }

    /** Fades at most 120 samples at each end in place. The caller must own [pcm]. */
    fun fadeEdges(pcm: FloatArray) {
        require(end <= pcm.size)
        val fade = minOf(MAX_FADE_SAMPLES, (end - start) / FADE_LENGTH_DIVISOR)
        for (offset in 0 until fade) {
            val gain = offset.toFloat() / maxOf(1, fade - 1)
            pcm[start + offset] *= gain
            pcm[end - 1 - offset] *= gain
        }
    }
}

/**
 * Maps token durations to PCM indices. Keep leading audio on the first part and never trim away a
 * whole part.
 */
internal fun pcmWindow(samples: Int, frames: LongArray, firstPart: Boolean): PcmWindow {
    require(samples > 0 && frames.size in 1..MAX_DURATION_TOKENS && frames.all { it in 0..MAX_FRAMES_PER_TOKEN })
    val samplesPerFrame = (samples / frames.sum().coerceAtLeast(1)).coerceAtLeast(1)
    fun padding(duration: Long) = (duration - 1).coerceAtLeast(0) * samplesPerFrame
    val trimmed = samples - padding(frames.last()).coerceAtMost(samples.toLong()).toInt()
    val end = if (trimmed > samplesPerFrame) trimmed else samples
    val start = if (firstPart) 0 else padding(frames.first()).coerceAtMost(end - 1L).toInt()
    return PcmWindow(start, end)
}
