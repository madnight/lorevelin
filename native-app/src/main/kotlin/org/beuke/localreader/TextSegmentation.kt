package org.beuke.localreader

import java.text.BreakIterator

private val words = Regex("\\S+")
private const val MAX_WORDS = 50
internal const val MAX_PHONEME_CHARS = 160
internal const val MIN_FIRST_PHONEME_CHARS = 48
internal const val DEFAULT_FIRST_PHONEME_CHARS = 96

/**
 * The idea of preferring clause boundaries was informed by Kanti's Script.kt at commit
 * 4d73083dec603a233cf683c209a82135a744e82f (Apache-2.0); implementation here is independent.
 *
 * Visits one line using the caller's plan-local cursor. Suppress false stops at language-specific
 * titles/abbreviations. The source is not normalized, translated or truncated.
 */
internal fun forEachSentence(
    line: String,
    iterator: BreakIterator,
    language: VoiceLanguage = VoiceLanguage.ENGLISH,
    emit: (String) -> Unit,
) {
    val protectedDots = nonTerminalDots(line, language)
    iterator.setText(line)
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        var mark = end - 1
        while (mark > start && line[mark].isWhitespace()) mark--
        if (mark !in protectedDots || end == line.length) {
            emit(line.substring(start, end))
            start = end
        }
        end = iterator.next()
    }
}

/**
 * Packs original words into bounded reading chunks; when necessary, a late clause boundary is
 * preferred over a split in the middle of a phrase. Whitespace normalization is unchanged.
 */
internal fun emitChunks(
    sentence: String,
    language: VoiceLanguage = VoiceLanguage.ENGLISH,
    emit: (String) -> Unit,
) = packWords(
    sentence, ChunkLimits(ReadingPlan.MAX_SEGMENT_LENGTH, MAX_WORDS, ReadingPlan.MAX_SEGMENT_LENGTH),
    protectedChunkEnds(sentence, language), emit,
)

/** Build bounded model calls independently of the visible text and saved progress. */
internal fun phonemeChunks(text: String, firstLimit: Int = MAX_PHONEME_CHARS): List<String> =
    buildList {
        val safeFirst = firstLimit.coerceIn(MIN_FIRST_PHONEME_CHARS, MAX_PHONEME_CHARS)
        packWords(text, ChunkLimits(MAX_PHONEME_CHARS, Int.MAX_VALUE, safeFirst), emptySet()) { add(it) }
    }

/** Immutable size constraints for both visible reading chunks and model phoneme calls. */
private data class ChunkLimits(val maxChars: Int, val maxWords: Int, val first: Int)

/** A word plus whether the following whitespace joins it to the next expression. */
private data class SpokenWord(val text: String, val protectedAfter: Boolean)

/**
 * Maintains a bounded pending window rather than splitting a whole book into a second list of
 * words. It can emit an unusually long word in Unicode-safe pieces without dropping code units.
 */
private fun packWords(
    text: String,
    limits: ChunkLimits,
    protectedEnds: Set<Int>,
    emit: (String) -> Unit,
) {
    var limit = limits.first
    val pending = ArrayDeque<SpokenWord>()
    var chars = 0

    fun flush(preferPause: Boolean) {
        if (pending.isEmpty()) return
        val count = if (preferPause) preferredBreak(pending, chars) else pending.size
        val part = List(count) { pending.removeFirst().text }.joinToString(" ")
        emit(part)
        limit = limits.maxChars
        chars = pending.sumOf { it.text.length } + (pending.size - 1).coerceAtLeast(0)
    }

    for (match in words.findAll(text)) {
        val word = match.value
        while (pending.isNotEmpty() &&
            (pending.size == limits.maxWords || chars + 1 + word.length > limit)
        ) {
            flush(preferPause = word.length <= limits.maxChars)
        }
        if (word.length > limit) {
            splitLongWord(word, limit, limits.maxChars, emit)
            limit = limits.maxChars
        } else {
            if (pending.isNotEmpty()) chars++
            pending.addLast(SpokenWord(word, match.range.last in protectedEnds))
            chars += word.length
        }
    }
    flush(preferPause = false)
}

/** A sentence end beats a clause mark, but never cut near the very beginning of the chunk. */
private fun preferredBreak(pending: List<SpokenWord>, chars: Int): Int {
    val minimum = chars / 2
    var length = 0
    var sentence = 0
    var clause = 0
    pending.forEachIndexed { index, word ->
        length += word.text.length + if (index == 0) 0 else 1
        val pause = SpeechPause.after(word.text)
        if (!word.protectedAfter && length >= minimum) {
            if (pause == SpeechPause.SENTENCE) sentence = index + 1
            if (pause == SpeechPause.CLAUSE) clause = index + 1
        }
    }
    val safeEnd = pending.indexOfLast { !it.protectedAfter } + 1
    return sentence.takeIf { it > 0 } ?: clause.takeIf { it > 0 }
        ?: safeEnd.takeIf { it > 0 } ?: pending.size
}

/** Keeps both halves of a Unicode surrogate pair in the same synthesis call. */
private fun splitLongWord(word: String, first: Int, limit: Int, emit: (String) -> Unit) {
    var start = 0
    var capacity = first
    while (start < word.length) {
        var end = minOf(start + capacity, word.length)
        if (end < word.length && word[end].isLowSurrogate()) end--
        emit(word.substring(start, end))
        start = end
        capacity = limit
    }
}

private const val CONTINUATION_PAUSE_SAMPLES = 1200
private const val CLAUSE_PAUSE_SAMPLES = 2400
private const val SENTENCE_PAUSE_SAMPLES = 4800
private const val PARAGRAPH_PAUSE_SAMPLES = 7200
private const val HEADING_PAUSE_SAMPLES = 8400

/** Additional quiet PCM between bounded native calls, at the model's 24 kHz sample rate. */
enum class SpeechPause(val samples: Int) {
    CONTINUATION(CONTINUATION_PAUSE_SAMPLES),
    CLAUSE(CLAUSE_PAUSE_SAMPLES),
    SENTENCE(SENTENCE_PAUSE_SAMPLES),
    PARAGRAPH(PARAGRAPH_PAUSE_SAMPLES),
    HEADING(HEADING_PAUSE_SAMPLES);

    companion object {
        /** Punctuation already present in the input determines the additional pause. */
        fun after(text: String): SpeechPause {
            val end = text.trimEnd { it.isWhitespace() || it in "\"'”’“„»«)]}" }.lastOrNull()
            return when (end) {
                '.', '!', '?', '…', '।', '॥' -> SENTENCE
                ',', ';', ':' -> CLAUSE
                else -> CONTINUATION
            }
        }
    }
}
