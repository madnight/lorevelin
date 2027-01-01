package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class PunctuationFlowTest {
    private val german = VoiceLanguage.GERMAN

    @Test
    fun germanDatesAndOrdinalsAreNotSentenceEnds() {
        val text = "Am 6. Dezember beginnt das 2. Kapitel. Der 3. Oktober ist ein Feiertag. " +
            "Vom 6. bis 8. Dezember ist Besuch geplant. Wir treffen uns am 06. 12. 2026."
        val expected = listOf(
            "Am 6. Dezember beginnt das 2. Kapitel.",
            "Der 3. Oktober ist ein Feiertag.",
            "Vom 6. bis 8. Dezember ist Besuch geplant.",
            "Wir treffen uns am 06. 12. 2026.",
        )
        assertEquals(expected, ReadingPlan.create(text, german).segments.map { it.text })
        val ranges = SystemTtsRanges.create(text, german)
        assertEquals(expected, ranges.map { it.text })
        assertEquals(expected, ranges.map { text.substring(it.start, it.end) })
    }

    @Test
    fun dateDotsRemainInsideOnePhonemizerPhrase() {
        val text = "Am 6. Dezember und am 06. 12. 2026. Danach am 7. Januar."
        val pieces = phonemizerPieces(text, german)
        assertEquals(listOf("Am 6. Dezember und am 06. 12. 2026", ".", " Danach am 7. Januar", "."),
            pieces.map { it.text })
        assertEquals(listOf(".", "."), pieces.filter { it.punctuation }.map { it.text })
    }

    @Test
    fun germanCalendarDatesUseCorrectSpokenOrdinalsAndNoExtraDots() {
        assertEquals("Am sechsten Dezember beginnt das zweite Kapitel.",
            SpokenText.normalize("Am 6. Dezember beginnt das 2. Kapitel.", german))
        assertEquals("dritter Oktober", SpokenText.normalize("3. Oktober", german))
        assertEquals("Der dritte Oktober ist frei.", SpokenText.normalize("Der 3. Oktober ist frei.", german))
        assertEquals("Vom sechsten bis achten Dezember.", SpokenText.normalize("Vom 6. bis 8. Dezember.", german))
        assertEquals("vom sechsten bis achten Dezember", SpokenText.normalize("vom 6.–8. Dezember", german))
        assertEquals("den einunddreißigsten März", SpokenText.normalize("den 31. März", german))
        assertEquals("am sechsten Dezember 2026", SpokenText.normalize("am 06.12.2026", german))
        assertEquals("am sechsten Dezember 2026", SpokenText.normalize("am 06. 12. 2026", german))
        assertEquals("im zwanzigsten Jahrhundert", SpokenText.normalize("im 20. Jahrhundert", german))
        assertEquals("Es waren 6. Danach ging er.", SpokenText.normalize("Es waren 6. Danach ging er.", german))
        assertEquals("Version 1.2.34", SpokenText.normalize("Version 1.2.34", german))
        assertEquals("https://example.org/06.12.2026", SpokenText.normalize("https://example.org/06.12.2026", german))
        assertEquals("12,5 und 10:30 Uhr", SpokenText.normalize("12,5 und 10:30 Uhr", german))
    }

    @Test
    fun genuineSentenceEndsAfterNumbersRemain() {
        val text = "Es waren 6. Danach ging er nach Hause. Das war 2026. Heute ist es anders."
        assertEquals(listOf("Es waren 6.", "Danach ging er nach Hause.", "Das war 2026.", "Heute ist es anders."),
            ReadingPlan.create(text, german).segments.map { it.text })
        assertEquals(4, phonemizerPieces(text, german).count { it.punctuation })
    }

    @Test
    fun commonGermanAbbreviationsReadAsWords() {
        val text = "Ca. 20 Personen, siehe Nr. 6 und Abb. 3."
        assertEquals("circa 20 Personen, siehe Nummer 6 und Abbildung 3.",
            SpokenText.normalize(text, german))
        assertEquals(listOf(text), ReadingPlan.create(text, german).segments.map { it.text })
    }

    @Test
    fun multipleInitialsAndGermanQuotationMarksKeepNaturalFlow() {
        val text = "J. R. R. Tolkien schrieb Bücher. Danach las er."
        for (language in listOf(german, VoiceLanguage.ENGLISH)) {
            assertEquals(listOf("J. R. R. Tolkien schrieb Bücher.", "Danach las er."),
                ReadingPlan.create(text, language).segments.map { it.text })
            assertEquals(listOf("J. R. R. Tolkien schrieb Bücher", ".", " Danach las er", "."),
                phonemizerPieces(text, language).map { it.text })
        }
        assertEquals(SpeechPause.SENTENCE, SpeechPause.after("„Guten Morgen!“"))
        assertEquals(SpeechPause.SENTENCE, SpeechPause.after("« Bonjour ! »"))
    }

    @Test
    fun chunkLimitDoesNotPreferAnOrdinalDotAsABreathingPoint() {
        val text = "Wort ".repeat(49) + "6. Dezember war ein Sonntag."
        val plan = ReadingPlan.create(text, german)
        assertTrue(plan.segments.all { it.text.length <= ReadingPlan.MAX_SEGMENT_LENGTH })
        assertTrue(plan.segments.none { it.text.endsWith("6.") })
        assertTrue(plan.segments.any { it.text.contains("6. Dezember") })
        assertEquals(text.trim(), plan.segments.joinToString(" ") { it.text })
    }

    @Test
    fun chunkLimitPreservesDateInflectionContext() {
        val text = "Wort ".repeat(49) + "am 6. Dezember war Besuch geplant."
        val chunks = ReadingPlan.create(text, german).segments.map { it.text }
        assertTrue(chunks.any { it.contains("am 6. Dezember") })
        assertEquals(text.trim(), chunks.joinToString(" "))
    }
}
