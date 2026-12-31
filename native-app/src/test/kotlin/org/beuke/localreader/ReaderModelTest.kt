package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class ReaderModelTest {
    @Test
    fun planProvidesParagraphPausesWithoutChangingTextProgress() {
        val plan = ReadingPlan.create("First. Second.\nThird.", VoiceLanguage.ENGLISH)
        assertEquals(SpeechPause.SENTENCE, plan.pauseAfter(0))
        assertEquals(SpeechPause.PARAGRAPH, plan.pauseAfter(1))
        assertEquals(SpeechPause.SENTENCE, plan.pauseAfter(2))
        assertEquals(1.0, plan.progress(Position(3, 0.0)), 0.0)
    }

    @Test
    fun paragraphFlagsSurviveWordAndLengthLimits() {
        val fifty = List(50) { "word" }.joinToString(" ")
        val long = "a".repeat(499) + "𐍈"
        val plan = ReadingPlan.create("$fifty extra\n\n$long end", VoiceLanguage.ENGLISH)
        assertEquals(
            listOf(
                Segment(fifty, true),
                Segment("extra", false),
                Segment("a".repeat(499), true),
                Segment("𐍈", false),
                Segment("end", false),
            ),
            plan.segments,
        )
    }

    @Test
    fun boundedSegmentsPreserveUnicodeAndContent() {
        val text = "Grüße aus Bremen. " + "𐍈".repeat(900) + "\n" + "Wort ".repeat(120)
        val chunks = ReadingPlan.create(text, VoiceLanguage.GERMAN)
        assertTrue(chunks.segments.all { it.text.length <= 500 })
        assertTrue(chunks.segments.all { it.text.firstOrNull()?.isLowSurrogate() != true })
        assertEquals(
            text.filterNot(Char::isWhitespace),
            chunks.segments.joinToString("") { it.text }.filterNot(Char::isWhitespace),
        )
    }

    @Test
    fun seekRoundTripsAndClamps() {
        val plan =
            ReadingPlan.create(
                "A simple sentence. Another much longer sentence. One more.",
                VoiceLanguage.ENGLISH,
            )
        for (i in 0..100) {
            val p = i / 100.0
            assertEquals(p, plan.progress(plan.seek(p)), 0.00001)
        }
        assertEquals(0.0, plan.progress(plan.seek(-1.0)), 0.00001)
        assertEquals(1.0, plan.progress(plan.seek(4.0)), 0.00001)
    }

    @Test
    fun savedSegmentBoundaryDoesNotSeekIntoPreviousAudio() {
        val plan = ReadingPlan.create("a".repeat(15) + "\n" + "b".repeat(7), VoiceLanguage.ENGLISH)
        val start = Position(1, 0.0)
        val progress = plan.progress(start)
        assertEquals(start, plan.seek(progress))
        assertEquals(0, plan.seek(Math.nextDown(progress)).index)
    }

    @Test
    fun longCompoundWordsDoNotExhaustTheStack() {
        val compound = "a-".repeat(20_000) + "b"
        assertEquals(2L, estimatedSeconds("$compound ".repeat(5), VoiceLanguage.ENGLISH))
    }

    @Test
    fun approximateDurationAndClock() {
        assertEquals(600L, estimatedSeconds("word ".repeat(1500), VoiceLanguage.ENGLISH))
        assertEquals(600L, estimatedSeconds("Wörter ".repeat(1350), VoiceLanguage.GERMAN))
        assertEquals("3:42", clock(222))
        assertEquals("1:05:01", clock(3901))
    }

    @Test
    fun emptyOrCorruptPositionIsSafe() {
        val plan = ReadingPlan.create(" ", VoiceLanguage.ENGLISH)
        assertEquals(0.0, plan.progress(Position(999, Double.NaN)), 0.0)
    }

    @Test
    fun languageAndVoiceAreValidated() {
        assertEquals(37, VoiceLanguage.entries.sumOf { it.voices.size })
        assertEquals(VoiceLanguage.GERMAN, VoiceLanguage.fromTag("de-DE"))
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.fromTag("xx"))
        assertEquals("nano:de:paul", VoiceLanguage.GERMAN.voice("Paul"))
    }
}
