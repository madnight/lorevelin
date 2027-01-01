package org.beuke.localreader

/** Audio cache keys distinguish deterministic neural context from the original ICU-only plan. */
internal fun resumeSpeech(plan: ReadingPlan, index: Int, pacing: PausePacing): ResumeSpeech {
    val context = if (plan.mode == ReaderSegmentation.SAT) {
        val block = plan.satBlock(index)
        listOf("sat-qembed4-v1", block.before, block.after, block.paragraphNext.toString()).joinToString("\u0000")
    } else null
    return ResumeSpeech(plan.segments[index].text, pacing, plan.pauseAfter(index), context)
}

/** Synthesize one bounded playback/export block; never pin an ICU fallback under a neural key. */
@Suppress("LongParameterList") // Explicit playback inputs shared by reader and export.
internal suspend fun renderReaderAudio(
    engine: NanoEngine, plan: ReadingPlan, index: Int, voice: Voice, writer: WavWriter, pacing: PausePacing,
): Boolean {
    if (plan.mode == ReaderSegmentation.SAT) {
        return engine.synthesizeReaderBlock(plan.satBlock(index), voice, writer, pacing, plan.language)
    }
    engine.synthesize(plan.segments[index].text, voice, writer, plan.pauseAfter(index), pacing)
    return true
}
