package org.beuke.localreader

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PausePacingAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun preferenceSurvivesFreshContextAndCacheRejectsDifferentPacing() {
        val root = File(context.cacheDir, "pacing-${System.nanoTime()}").apply { mkdirs() }
        val preferencesName = root.name
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences(preferencesName, mode)
        }
        try {
            assertEquals(PausePacing.NORMAL, PausePreferences.get(isolated))
            PausePreferences.set(isolated, PausePacing.LONG)
            assertEquals(PausePacing.LONG, PausePreferences.get(ContextWrapper(isolated)))
            val clips = ResumeClipStore(isolated)
            val voice = Voice(VoiceLanguage.ENGLISH, VoiceLanguage.ENGLISH.voices.first())
            val wav = File(root, "source.wav")
            WavWriter(wav).use { it.append(FloatArray(24000) { .2f }) }
            clips.pin("article", voice, 0, "Hello.", wav, 1000, PausePacing.LONG, SpeechPause.PARAGRAPH)
            val dest = File(root, "restored.wav")
            val restored = clips.restore("article", voice, 0, "Hello.", dest, PausePacing.LONG, SpeechPause.PARAGRAPH)
            assertEquals(1000L, restored)
            assertNull(clips.restore("article", voice, 0, "Hello.", dest, PausePacing.NORMAL, SpeechPause.PARAGRAPH))
            assertNull(clips.restore("article", voice, 0, "Hello.", dest, PausePacing.LONG, SpeechPause.SENTENCE))
        } finally {
            context.deleteSharedPreferences(preferencesName)
            root.deleteRecursively()
        }
    }

    @Test
    fun streamingSynthesisUsesExactConfiguredFinalSilence() = runBlocking {
        val voice = Voice(VoiceLanguage.ENGLISH, VoiceLanguage.ENGLISH.voices.first())
        val engine = context.graph.synthesis
        for (pacing in PausePacing.entries) {
            var last = 0
            var hasSpeech = false
            var lastSilent = false
            engine.synthesizePcm("Hello.", voice, 1f, pauseAfter = SpeechPause.SENTENCE, pacing = pacing) {
                pcm, start, end ->
                last = end - start
                lastSilent = (start until end).all { pcm[it] == 0f }
                hasSpeech = hasSpeech || !lastSilent
            }
            assertTrue(hasSpeech)
            assertTrue(lastSilent)
            assertEquals(pacing.samples(SpeechPause.SENTENCE.samples), last)
        }
    }
}
