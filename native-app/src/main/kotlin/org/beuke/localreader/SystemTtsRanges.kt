package org.beuke.localreader

import java.text.BreakIterator
import java.util.Locale

/** A segment of an external request and its original, exclusive UTF-16 offsets. */
internal data class TtsRange(val text: String, val start: Int, val end: Int)

/** Reuses the reader's bounded segmentation without confusing normalized and original offsets. */
internal object SystemTtsRanges {
    private val lines = Regex("[^\\r\\n]+")
    private val words = Regex("\\S+")
    private val whitespace = Regex("\\s+")

    /**
     * Return ranges into the actual request (including repeated words, original spacing and
     * surrogate pairs). No access to articles or persistence is needed.
     */
    fun create(text: String, language: VoiceLanguage): List<TtsRange> {
        val result = mutableListOf<TtsRange>()
        val iterator = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language.tag))
        for (match in lines.findAll(text)) {
            val line = match.value.trim()
            if (line.isEmpty()) continue
            var sentenceOffset = match.range.first + match.value.indexOf(line)
            forEachSentence(line, iterator, language) { sentence ->
                result.addAll(rangesForSentence(sentence, sentenceOffset, language))
                sentenceOffset += sentence.length
            }
        }
        return result
    }

    /** Match normalized chunks monotonically against the original sentence, never by global search. */
    private fun rangesForSentence(sentence: String, sentenceOffset: Int, language: VoiceLanguage): List<TtsRange> {
        val ranges = mutableListOf<TtsRange>()
        var cursor = 0
        emitChunks(sentence, language) { chunk ->
            var start = -1
            for (word in words.findAll(chunk)) {
                val spaces = whitespace.matchAt(sentence, cursor)
                if (spaces != null) cursor = spaces.range.last + 1
                check(sentence.startsWith(word.value, cursor)) { "Invalid TTS segment mapping" }
                if (start < 0) start = cursor
                cursor += word.value.length
            }
            check(start >= 0)
            ranges.add(TtsRange(chunk, start + sentenceOffset, cursor + sentenceOffset))
        }
        return ranges
    }
}
