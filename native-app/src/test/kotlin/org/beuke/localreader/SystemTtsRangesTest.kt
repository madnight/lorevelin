package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class SystemTtsRangesTest {
    @Test
    fun originalUtf16IndicesIncludeUnevenWhitespaceAndDuplicateSentences() {
        val text = "  First  sentence.\r\n\tFirst\tsentence.\n\nLast 🙂 sentence.  "
        val ranges = SystemTtsRanges.create(text, VoiceLanguage.ENGLISH)
        assertEquals(listOf("First sentence.", "First sentence.", "Last 🙂 sentence."), ranges.map { it.text })
        assertEquals(listOf("First  sentence.", "First\tsentence.", "Last 🙂 sentence."), ranges.map {
            text.substring(it.start, it.end)
        })
        assertTrue(ranges.zipWithNext().all { (a, b) -> a.end <= b.start })
    }

    @Test
    fun chunksMatchReadingPlanAndPreserveLongUnicodeWord() {
        val text = "A".repeat(499) + "🙂" + "B".repeat(501) + " " + "word  ".repeat(120)
        val ranges = SystemTtsRanges.create(text, VoiceLanguage.ENGLISH)
        val planned = ReadingPlan.create(text, VoiceLanguage.ENGLISH).segments.map { it.text }
        assertEquals(planned, ranges.map { it.text })
        assertTrue(ranges.all { it.text.length <= ReadingPlan.MAX_SEGMENT_LENGTH })
        assertTrue(ranges.none { text[it.start].isLowSurrogate() || text[it.end - 1].isHighSurrogate() })
        assertEquals(
            text.filterNot(Char::isWhitespace),
            ranges.joinToString("") { it.text }.filterNot(Char::isWhitespace),
        )
    }

    @Test
    fun supportedScriptsAndBlankInputs() {
        val text = "  Guten Morgen.\n   नमस्ते।  Русский текст.\n"
        for (language in VoiceLanguage.entries) {
            val ranges = SystemTtsRanges.create(text, language)
            assertEquals(ReadingPlan.create(text, language).segments.map { it.text }, ranges.map { it.text })
            assertTrue(ranges.all { it.start >= 0 && it.end <= text.length && it.end > it.start })
        }
        assertTrue(SystemTtsRanges.create(" \n\t", VoiceLanguage.ENGLISH).isEmpty())
    }
}
