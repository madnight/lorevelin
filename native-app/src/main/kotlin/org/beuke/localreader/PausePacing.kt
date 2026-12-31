package org.beuke.localreader

private const val LONG_PAUSE_NUMERATOR = 3

/** Scale only the additional silence, leaving the model voice and playback speed unchanged. */
enum class PausePacing(val label: String, private val numerator: Int) {
    SHORT("Short", 1), NORMAL("Normal", 2), LONG("Long", LONG_PAUSE_NUMERATOR);

    /** Exact integer scaling of the bounded sample counts at 24 kHz. */
    fun samples(base: Int): Int = Math.multiplyExact(base, numerator) / 2

    companion object {
        /** Unrecognized or missing values (including old export requests) use original pacing. */
        fun decode(value: String?): PausePacing = entries.firstOrNull { it.name == value } ?: NORMAL
    }
}
