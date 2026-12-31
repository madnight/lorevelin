package org.beuke.localreader

/**
 * Estimates milliseconds per token of recent native inference, keyed by language. The owner calls
 * this under its synthesis permit. It never uses article content, audio playback or caller IO.
 */
internal class FirstPartPolicy {
    private val costByLanguage = mutableMapOf<VoiceLanguage, Double>()

    /**
     * A first interactive chunk targets about 400 ms of inference time. The short default and
     * lower/upper token limits remain safe irrespective of individual timing fluctuations.
     * Full-file callers render a complete segment; additional model calls cannot hasten that path.
     */
    fun limit(language: VoiceLanguage, priority: SynthesisPriority): Int {
        val cost = costByLanguage[language]
        return when {
            priority == SynthesisPriority.NORMAL -> MAX_PHONEME_CHARS
            cost == null -> DEFAULT_FIRST_PHONEME_CHARS
            else -> (TARGET_MS / cost).toInt().coerceIn(MIN_FIRST_PHONEME_CHARS, MAX_PHONEME_CHARS)
        }
    }

    /** Update a bounded exponentially weighted estimate from an actual completed forward pass. */
    fun record(language: VoiceLanguage, elapsedNanos: Long, tokens: Int) {
        if (elapsedNanos <= 0 || tokens <= 0) return
        val cost = (elapsedNanos / NS_PER_MS / tokens).coerceAtLeast(MIN_COST_MS)
        val previous = costByLanguage[language]
        costByLanguage[language] =
            if (previous == null) cost else previous * HISTORY_WEIGHT + cost * NEW_WEIGHT
    }

    private companion object {
        const val TARGET_MS = 400.0
        const val NS_PER_MS = 1_000_000.0
        const val MIN_COST_MS = 0.01
        const val HISTORY_WEIGHT = 0.75
        const val NEW_WEIGHT = 0.25
    }
}
