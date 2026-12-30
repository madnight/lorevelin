package org.beuke.localreader

/** Half-open sample interval after trimming model boundary padding. Never empty. */
internal data class PcmWindow(val start: Int, val end: Int) {
    init {
        require(start >= 0 && end > start)
    }

    /** Fades at most 120 samples at each end in place. The caller must own [pcm]. */
    fun fadeEdges(pcm: FloatArray) {
        require(end <= pcm.size)
        val fade = minOf(120, (end - start) / 8)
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
    require(samples > 0 && frames.size in 1..1024 && frames.all { it in 0..10000 })
    val samplesPerFrame = (samples / frames.sum().coerceAtLeast(1)).coerceAtLeast(1)
    fun padding(duration: Long) = (duration - 1).coerceAtLeast(0) * samplesPerFrame
    val trimmed = samples - padding(frames.last()).coerceAtMost(samples.toLong()).toInt()
    val end = if (trimmed > samplesPerFrame) trimmed else samples
    val start = if (firstPart) 0 else padding(frames.first()).coerceAtMost(end - 1L).toInt()
    return PcmWindow(start, end)
}
