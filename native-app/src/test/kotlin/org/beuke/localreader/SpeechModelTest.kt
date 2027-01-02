package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class SpeechModelTest {
    @Test
    fun modelIdsPreserveLegacyPrefixAndRejectUnavailableNames() {
        val english = VoiceLanguage.ENGLISH
        assertEquals("nano:en:eleanor", Voice(english, "Eleanor").id)
        assertEquals("mini:en:eleanor", Voice(english, "Eleanor", SpeechModel.MINI).id)
        assertEquals("mini:de:lena", Voice.resolve("nano:de:paul", english, SpeechModel.MINI).id)
        assertEquals("mini:en:diana", Voice.resolve("mini:en:diana", english, SpeechModel.MINI).id)
        assertEquals("nano:en:eleanor", Voice.resolve("mini:en:diana", english).id)
    }

    @Test
    fun miniUsesSharedGraphButDistinctLanguagePacksAndRevisionCache() {
        assertEquals(1, VoiceLanguage.entries.map(SpeechModel.MINI::graphPath).distinct().size)
        assertEquals(8, VoiceLanguage.entries.map(SpeechModel.NANO::graphPath).distinct().size)
        for (model in SpeechModel.entries) {
            assertEquals(8, VoiceLanguage.entries.map(model::voicePackPath).distinct().size)
            assertEquals(40, model.revision.length)
            assertTrue(VoiceLanguage.entries.all { model.voices(it).isNotEmpty() })
        }
        assertNotEquals(SpeechModel.NANO.revision, SpeechModel.MINI.revision)
    }

    @Test
    fun switchingModelRetainsOriginalArticleVoiceAndProgress() {
        val article = Article("id", "title", VoiceLanguage.ENGLISH, null, 10,
            voice = "nano:de:paul", progress = .37)
        assertEquals("nano:de:paul", article.voiceFor(SpeechModel.NANO))
        assertEquals("mini:de:lena", article.voiceFor(SpeechModel.MINI))
        val chosen = article.copy(miniVoice = "mini:de:felix")
        assertEquals("mini:de:felix", chosen.voiceFor(SpeechModel.MINI))
        assertEquals("nano:de:paul", chosen.voiceFor(SpeechModel.NANO))
        assertEquals(.37, chosen.progress, 0.0)
    }
}
