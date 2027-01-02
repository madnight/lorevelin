package org.beuke.localreader

import android.content.ContextWrapper
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MiniModelAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** Test genuine CPU speech in every bundled Mini language, then switch to Nano and back. */
    @Test
    fun allEightMiniLanguagesAndModelSwitchesOffline() = runBlocking {
        val engine = context.graph.synthesis
        engine.releaseIdleModel()
        try {
            for ((language, text) in samples) {
                val mini = Voice(language, SpeechModel.MINI.voices(language).first(), SpeechModel.MINI)
                validateSpeech(engine, mini, text)
            }
            val english = VoiceLanguage.ENGLISH
            validateSpeech(engine, Voice(english, "Eleanor"), "Good morning.")
            validateSpeech(engine, Voice(english, "Eleanor", SpeechModel.MINI), "Good morning.")
            assertTrue(engine.releaseIdleModel())
        } finally {
            engine.releaseIdleModel()
        }
    }

    /** A corrupt cache is reported clearly, removed, and regenerated on the next request. */
    @Test
    fun corruptedMiniGraphFailsWithoutPoisoningTheNextSynthesis() = runBlocking {
        val root = File(context.cacheDir, "corrupt-mini-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getCacheDir(): File = root
        }
        context.graph.synthesis.releaseIdleModel()
        val model = SpeechModel.MINI
        val english = VoiceLanguage.ENGLISH
        val voice = Voice(english, "Eleanor", model)
        val cache = File(root, "speech-model-${model.tag}-${model.revision}").apply { mkdirs() }
        val graph = File(cache, model.graphPath(english).substringAfterLast('/'))
        graph.writeText("invalid model")
        val engine = NanoEngine(isolated)
        try {
            val error = runCatching {
                engine.synthesizePcm("Good morning.", voice, 1f) { _, _, _ -> }
            }.exceptionOrNull()
            assertTrue(error is IOException && error.message.orEmpty().contains(model.title))
            assertFalse(graph.exists())
            validateSpeech(engine, voice, "Good morning.")
            engine.releaseIdleModel()
            val pack = File(cache, model.voicePackPath(english).substringAfterLast('/'))
            pack.writeText("invalid pack")
            val packError = runCatching {
                engine.synthesizePcm("Good morning.", voice, 1f) { _, _, _ -> }
            }.exceptionOrNull()
            assertTrue(packError is IOException && packError.message.orEmpty().contains(model.title))
            assertFalse(pack.exists())
            validateSpeech(engine, voice, "Good morning.")
        } finally {
            engine.releaseIdleModel()
            root.deleteRecursively()
        }
    }

    /** Measure synthesis wall time and first non-silent PCM; this does not time speaker output. */
    private suspend fun validateSpeech(engine: NanoEngine, voice: Voice, text: String) {
        val start = SystemClock.elapsedRealtime()
        var first = -1L
        var frames = 0L
        engine.synthesizePcm(text, voice, 1f) { pcm, from, to ->
            assertTrue((from until to).all { pcm[it].isFinite() })
            if (first < 0 && (from until to).any { kotlin.math.abs(pcm[it]) > .006f })
                first = SystemClock.elapsedRealtime() - start
            frames += to - from
        }
        assertTrue("Actual non-silent PCM required for ${voice.id}", first >= 0 && frames > PCM_SAMPLE_RATE / 10)
        val elapsed = SystemClock.elapsedRealtime() - start
        Log.i("LorevelinKotlinTest", "MODEL ${voice.id} frames=$frames wall_ms=$elapsed " +
            "first_pcm_ms=$first pss_kib=${Debug.getPss()}")
    }

    private companion object {
        val samples = mapOf(
            VoiceLanguage.ENGLISH to "Good morning. The library is open today.",
            VoiceLanguage.GERMAN to "Guten Morgen. Die Bibliothek ist heute geöffnet.",
            VoiceLanguage.SPANISH to "Buenos días. La biblioteca está abierta hoy.",
            VoiceLanguage.ITALIAN to "Buongiorno. La biblioteca è aperta oggi.",
            VoiceLanguage.PORTUGUESE to "Bom dia. A biblioteca está aberta hoje.",
            VoiceLanguage.RUSSIAN to "Доброе утро. Библиотека сегодня открыта.",
            VoiceLanguage.HINDI to "सुप्रभात। पुस्तकालय आज खुला है।",
            VoiceLanguage.FRENCH to "Bonjour. La bibliothèque est ouverte aujourd’hui.",
        )
    }
}
