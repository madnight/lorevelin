package org.beuke.localreader

import java.text.BreakIterator
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class SpeechTextTest {
    @Test
    fun localizedAbbreviationsAndNumbersDoNotLeakEnglish() {
        assertEquals("zum Beispiel 12,5 Prozent", SpokenText.normalize("z. B. 12,5 %", VoiceLanguage.GERMAN))
        assertEquals("for example 12.5 percent", SpokenText.normalize("e.g. 12.5%", VoiceLanguage.ENGLISH))
        assertEquals("por ejemplo 7 por ciento", SpokenText.normalize("p. ej. 7 %", VoiceLanguage.SPANISH))
        assertEquals("ad esempio 7 per cento", SpokenText.normalize("ad es. 7 %", VoiceLanguage.ITALIAN))
        assertEquals("por exemplo 7 por cento", SpokenText.normalize("p. ex. 7 %", VoiceLanguage.PORTUGUESE))
        assertEquals("то есть 7 процентов", SpokenText.normalize("т. е. 7 %", VoiceLanguage.RUSSIAN))
        assertEquals("उदाहरण के लिए ७ प्रतिशत", SpokenText.normalize("उदा. ७ %", VoiceLanguage.HINDI))
        assertEquals("par exemple 7 pour cent", SpokenText.normalize("p. ex. 7 %", VoiceLanguage.FRENCH))
    }

    @Test
    fun russianPercentUsesGrammaticalNumber() {
        val lang = VoiceLanguage.RUSSIAN
        assertEquals("1 процент, 23 процента, 11 процентов, 12,5 процента",
            SpokenText.normalize("1%, 23%, 11%, 12,5%", lang))
    }

    @Test
    fun ambiguousTextAndNonEnglishLettersSurvive() {
        val text = "Größe, Straße, cœur, ação, Москва, हिन्दी. https://example.de/a?q=5%20&v=1.2"
        VoiceLanguage.entries.forEach { assertEquals(text, SpokenText.normalize(text, it)) }
        assertEquals("x 5 % 2 und 50/50", SpokenText.normalize("x 5 % 2 und 50/50", VoiceLanguage.GERMAN))
    }

    @Test
    fun numericPunctuationRemainsInsideThePhonemizerInput() {
        val text = "Um 10:30 Uhr waren es 12,5. Dr. Müller sagte: gut!"
        val parts = phonemizerPieces(text, VoiceLanguage.GERMAN)
        assertEquals(
            listOf("Um 10:30 Uhr waren es 12,5", ".", " Dr. Müller sagte", ":", " gut", "!"),
            parts.map { it.text },
        )
        assertEquals(text, parts.joinToString("") { it.text })
    }

    @Test
    fun titleAndDottedAbbreviationAreNotSeparateSentences() {
        val text = "Dr. Müller hat z. B. Deutsch unterrichtet. Danach ging er nach Hause."
        val output = mutableListOf<String>()
        forEachSentence(text, BreakIterator.getSentenceInstance(Locale.GERMAN), VoiceLanguage.GERMAN) {
            output.add(it.trim())
        }
        assertEquals(listOf("Dr. Müller hat z. B. Deutsch unterrichtet.", "Danach ging er nach Hause."), output)
    }

    @Test
    fun phonemeChunksPreferBreathingPointsAndStayBounded() {
        val clause = "a ".repeat(34).trim() + ","
        val sentence = "$clause " + "b ".repeat(50).trim() + "."
        val parts = phonemeChunks(sentence, firstLimit = 96)
        assertEquals(clause, parts.first())
        assertTrue(parts.first().length <= 96)
        assertTrue(parts.all { it.length <= 160 })
        assertEquals(sentence, parts.joinToString(" "))
        assertTrue(SpeechPause.HEADING.samples > SpeechPause.PARAGRAPH.samples)
        assertTrue(SpeechPause.PARAGRAPH.samples > SpeechPause.SENTENCE.samples)
        assertTrue(SpeechPause.SENTENCE.samples > SpeechPause.CLAUSE.samples)
        assertTrue(SpeechPause.CLAUSE.samples > SpeechPause.CONTINUATION.samples)
    }
}
