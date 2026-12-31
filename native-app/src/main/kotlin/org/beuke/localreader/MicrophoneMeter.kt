package org.beuke.localreader

import kotlin.math.sqrt

/** Bounded, 20 Hz rolling RMS history derived from the microphone's actual normalized PCM. */
internal class MicrophoneMeter(private val publish: (List<Float>) -> Unit) {
    private val history = ArrayDeque(List(HISTORY_SIZE) { 0f })
    private var squares = 0.0
    private var samples = 0

    /** Accumulate complete 50 ms windows, independently of AudioRecord's read boundaries. */
    fun accept(input: FloatArray) {
        for (sample in input) {
            val value = sample.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
            squares += (value * value).toDouble()
            samples++
            if (samples == WINDOW_SAMPLES) finishWindow()
        }
    }

    /** Apply a small noise floor and publish a fresh immutable history, never raw PCM. */
    private fun finishWindow() {
        val rms = sqrt(squares / samples).toFloat()
        history.removeFirst()
        history.addLast(((rms - SILENCE_FLOOR) / (FULL_SCALE - SILENCE_FLOOR)).coerceIn(0f, 1f))
        squares = 0.0
        samples = 0
        publish(history.toList())
    }

    companion object {
        const val HISTORY_SIZE = 40
        private const val WINDOWS_PER_SECOND = 20
        private const val WINDOW_SAMPLES = ASR_SAMPLE_RATE / WINDOWS_PER_SECOND
        private const val SILENCE_FLOOR = 0.006f
        private const val FULL_SCALE = 0.25f

        /** Flat initial state while the microphone opens. */
        fun emptyHistory(): List<Float> = List(HISTORY_SIZE) { 0f }
    }
}
