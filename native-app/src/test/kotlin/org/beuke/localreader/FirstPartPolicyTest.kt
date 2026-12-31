package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class FirstPartPolicyTest {
    @Test
    fun firstInteractivePartUsesMeasuredLanguageSpecificHistoryAndHardBounds() {
        val policy = FirstPartPolicy()
        val en = VoiceLanguage.ENGLISH
        val de = VoiceLanguage.GERMAN
        assertEquals(96, policy.limit(en, SynthesisPriority.SYSTEM_TTS))
        policy.record(en, 2_000_000_000L, 100)
        assertEquals(48, policy.limit(en, SynthesisPriority.SYSTEM_TTS))
        policy.record(de, 100_000_000L, 100)
        assertEquals(160, policy.limit(de, SynthesisPriority.SYSTEM_TTS))
        assertEquals(160, policy.limit(en, SynthesisPriority.NORMAL))
        assertEquals(96, policy.limit(VoiceLanguage.HINDI, SynthesisPriority.SYSTEM_TTS))
    }

    @Test
    fun zeroTimingsCannotCorruptHistory() {
        val policy = FirstPartPolicy()
        val lang = VoiceLanguage.GERMAN
        policy.record(lang, 0, 100)
        policy.record(lang, 100_000_000, 0)
        assertEquals(96, policy.limit(lang, SynthesisPriority.SYSTEM_TTS))
    }
}
