package org.beuke.localreader

import java.text.BreakIterator

private val words = Regex("\\S+")
private const val MAX_WORDS = 50

/**
 * Visits one line using the caller's plan-local iterator. The iterator is not shared across
 * threads.
 */
internal fun forEachSentence(line: String, iterator: BreakIterator, emit: (String) -> Unit) {
    iterator.setText(line)
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        emit(line.substring(start, end))
        start = end
        end = iterator.next()
    }
}

/** Packs words of one sentence into synthesis-sized chunks, normalizing intervening whitespace. */
internal fun emitChunks(sentence: String, emit: (String) -> Unit) {
    val chunk = StringBuilder()
    var count = 0
    fun flush() {
        if (chunk.isNotEmpty()) emit(chunk.toString())
        chunk.setLength(0)
        count = 0
    }
    for (match in words.findAll(sentence)) {
        val word = match.value
        if (word.length > ReadingPlan.MAX_SEGMENT_LENGTH) {
            flush()
            splitLongWord(word, emit)
            continue
        }
        if (
            count == MAX_WORDS ||
                (count > 0 && chunk.length + 1 + word.length > ReadingPlan.MAX_SEGMENT_LENGTH)
        )
            flush()
        if (count > 0) chunk.append(' ')
        chunk.append(word)
        count++
    }
    flush()
}

/** Keeps both halves of a Unicode surrogate pair in the same synthesis call. */
private fun splitLongWord(word: String, emit: (String) -> Unit) {
    var start = 0
    while (start < word.length) {
        var end = minOf(start + ReadingPlan.MAX_SEGMENT_LENGTH, word.length)
        if (end < word.length && word[end].isLowSurrogate()) end--
        emit(word.substring(start, end))
        start = end
    }
}
