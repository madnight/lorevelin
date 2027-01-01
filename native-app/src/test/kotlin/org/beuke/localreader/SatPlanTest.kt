package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class SatPlanTest {
    @Test
    fun neuralBlocksPreserveCanonicalProgressAndParagraphs() {
        val text = "Am 6. Dezember kommt der Nikolaus. Danach feiern wir.\n" + "Wort ".repeat(90) + "Ende."
        val old = ReadingPlan.create(text, VoiceLanguage.GERMAN)
        val next = ReadingPlan.create(text, VoiceLanguage.GERMAN, ReaderSegmentation.SAT)
        assertEquals(old.totalCharacters, next.totalCharacters)
        assertEquals(old.segments.joinToString("") { it.text }.filterNot(Char::isWhitespace),
            next.segments.joinToString("") { it.text }.filterNot(Char::isWhitespace))
        assertTrue(next.segments.all { it.text.length <= 500 && it.text.split(' ').size <= 50 })
        assertEquals(old.segments.count { it.paragraph }, next.segments.count { it.paragraph })
        assertTrue(next.segments.size < old.segments.size)
        for (i in 0..100) {
            val p = i / 100.0
            assertEquals(old.progress(old.seek(p)), next.progress(next.seek(p)), 0.000001)
        }
        assertEquals("Am 6. Dezember kommt der Nikolaus. Danach feiern wir.", next.segments.first().text)
    }

    @Test
    fun noArtificialFullStopAtUnconfirmedBlockBoundary() {
        val block = SatBlock("Die Zahl lautet 6.", "", "Dezember ist ein Monat.", false)
        val rendered = renderSatBlock(block, emptySet(), VoiceLanguage.GERMAN)
        assertEquals(listOf("Die Zahl lautet 6."), rendered.map { it.text })
        assertEquals(SpeechPause.CONTINUATION, rendered.last().pause)
        val real = renderSatBlock(block, setOf(block.end), VoiceLanguage.GERMAN)
        assertEquals(SpeechPause.SENTENCE, real.last().pause)
    }

    @Test
    fun modelSeparatesOnlyConfirmedPunctuationAndPreservesUnicode() {
        val block = SatBlock("Hallo 🙂! Danach öffnet er z. B. das Fenster. Gut.", "Vorher.", "Weiter.", false)
        val end1 = block.start + block.text.indexOf("! ") + 1
        val end2 = block.start + block.text.indexOf("Fenster.") + "Fenster.".length
        val parts = renderSatBlock(block, setOf(end1, end2, block.end), VoiceLanguage.GERMAN)
        assertEquals(listOf("Hallo 🙂!", "Danach öffnet er z. B. das Fenster.", "Gut."), parts.map { it.text })
        assertEquals(block.text.filterNot(Char::isWhitespace),
            parts.joinToString("") { it.text }.filterNot(Char::isWhitespace))
        assertTrue(parts.all { it.pause == SpeechPause.SENTENCE })
    }

    @Test
    fun fallbackPreservesBlockScopeAndParagraphPause() {
        val block = SatBlock("First. Second.", "Previous.", "", true)
        val parts = renderSatBlock(block, null, VoiceLanguage.ENGLISH)
        assertEquals(listOf("First.", "Second."), parts.map { it.text })
        assertEquals(SpeechPause.PARAGRAPH, parts.last().pause)
    }

    @Test
    fun fallbackOffsetsRespectWhitespaceQuotesAndAdjacentBlocks() {
        val block = SatBlock("Am 6. Dezember kommt er.  Er sagt: „Hallo!“", "Vorher. ", "Danach.", false)
        val parts = renderSatBlock(block, null, VoiceLanguage.GERMAN)
        assertEquals(listOf("Am 6. Dezember kommt er.", "Er sagt: „Hallo!“"), parts.map { it.text })
        assertEquals(SpeechPause.SENTENCE, parts.last().pause)
        val plan = ReadingPlan.create(
            "Erster Absatz.\n" + "Wort ".repeat(48) + "6. Dezember endet.\nNeuer Absatz.",
            VoiceLanguage.GERMAN, ReaderSegmentation.SAT,
        )
        assertTrue(plan.satBlock(0).after.isEmpty())
        assertTrue(plan.satBlock(0).paragraphNext)
        assertEquals("", plan.satBlock(plan.segments.lastIndex).before)
    }

    @Test
    fun convertsNativeUtf8OffsetsIntoUtf16WithoutSplittingSurrogates() {
        val tokens = satTokens("A🙂é.", intArrayOf(42, 1, 83, 5, 23, 7, 5, 8))
        assertEquals(listOf(42L,83L,23L,5L), tokens.map { it.id })
        assertEquals(listOf(1,3,4,5), tokens.map { it.end })
    }

    @Test
    fun overlappingWindowsCoverEveryTokenExactlyOnceOrTwice() {
        val windows = satWindows(1200)
        assertEquals(listOf(0, 256, 512, 690), windows.map { it.first })
        assertTrue(windows.all { it.last - it.first + 1 <= 510 })
        assertEquals((0 until 1200).toSet(), windows.flatMap { it.toList() }.toSet())
    }
}
