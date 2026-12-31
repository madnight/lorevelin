package org.beuke.localreader

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineAsrTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Actual shared native TTS+ASR runtime, decoder/resampling and German/English round-trip. */
    @Test
    fun nativeEnglishAndGermanSpeechToText() = runBlocking {
        roundtrip(VoiceLanguage.ENGLISH, "Eleanor", "The weather today is sunny and warm.",
            listOf("weather", "sunny", "warm"))
        roundtrip(VoiceLanguage.GERMAN, "Anna", "Heute ist das Wetter schön und warm.",
            listOf("wetter", "schön", "warm"))
    }

    /** Use known synthetic spoken text rather than distributing a private or copyrighted recording. */
    private suspend fun roundtrip(language: VoiceLanguage, name: String, prompt: String, keywords: List<String>) {
        val file = File.createTempFile("asr-test-", ".wav", context.cacheDir)
        try {
            val engine = context.graph.synthesis
            val seconds = WavWriter(file).use { writer ->
                engine.synthesize(prompt, Voice(language, name), writer)
                writer.durationMs / 1000.0
            }
            val result = StringBuilder()
            val start = SystemClock.elapsedRealtime()
            val baseline = Debug.getPss()
            var peak = baseline
            OfflineAsr.open(context, language).use { asr ->
                peak = maxOf(peak, Debug.getPss())
                AsrAudioFile.decodeFixture(file) { samples ->
                    asr.accept(samples) { result.append(it).append(' ') }
                    peak = maxOf(peak, Debug.getPss())
                }
                asr.finish { result.append(it).append(' ') }
                peak = maxOf(peak, Debug.getPss())
            }
            val normalized = result.toString().lowercase(Locale.ROOT)
            assertTrue("Expected recognizable synthetic speech in ${language.tag}",
                keywords.count { it in normalized } >= 2)
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.i("LorevelinAsrTest", "${language.tag}: audioSeconds=$seconds elapsedMs=$elapsed peakPssKiB=$peak")
            assertTrue("ASR memory exceeded two GiB", peak < 2 * 1024 * 1024)
        } finally { file.delete() }
    }

    /** Silence should not hallucinate text, and a fresh session must be reusable after closing. */
    @Test
    fun silenceDoesNotProduceTranscript() = runBlocking {
        repeat(2) {
            val words = mutableListOf<String>()
            OfflineAsr.open(context, VoiceLanguage.ENGLISH).use { asr ->
                repeat(8) { asr.accept(FloatArray(ASR_INPUT_CHUNK)) { words.add(it) } }
                asr.finish { words.add(it) }
            }
            assertTrue(words.isEmpty())
        }
    }
}
