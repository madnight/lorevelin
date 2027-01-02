package org.beuke.localreader

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the installed engine through Android's public client API, offline. */
@RunWith(AndroidJUnit4::class)
class SystemTtsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Discovery and voice enumeration must come from the installed Lorevelin engine. */
    @Test
    fun systemEngineAdvertisesAllOfflineVoices() {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(context.packageName)
        val service = context.packageManager.resolveService(intent, PackageManager.MATCH_DEFAULT_ONLY)
        assertNotNull("Lorevelin is not discoverable as a system TTS engine", service)
        assertTrue(checkNotNull(service).serviceInfo.exported)
        withEngine { engine ->
            val expected = SpeechModel.entries.flatMap { model ->
                VoiceLanguage.entries.flatMap { language ->
                    model.voices(language).map { Voice(language, it, model).id }
                }
            }.toSet()
            assertEquals(expected, engine.voices.map { it.name }.toSet())
            assertTrue(engine.voices.none { it.isNetworkConnectionRequired })
            assertTrue(engine.setLanguage(Locale.GERMANY) >= TextToSpeech.LANG_AVAILABLE)
            assertEquals("de", engine.voice.locale.language)
            assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, engine.isLanguageAvailable(Locale.JAPAN))
        }
    }

    /** The public client writes non-silent, valid PCM using different local voices. */
    @Test
    fun systemEngineSynthesizesEnglishAndGermanToFile() = withEngine { engine ->
        val cases = listOf(
            "nano:en:eleanor" to "This is an offline speech test. The next sentence is another chunk.",
            "nano:de:paul" to "Guten Morgen. Dies ist ein Test der deutschen Stimme.",
        )
        for ((voiceName, sentence) in cases) {
            val voice = engine.voices.single { it.name == voiceName }
            assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
            val file = File.createTempFile("system-tts-", ".wav", context.cacheDir)
            try {
                synthesize(engine, sentence, file)
                assertNonSilentWav(file)
            } finally {
                file.delete()
            }
        }
    }

    /** Both model families remain addressable through explicitly named system voices. */
    @Test
    fun systemEngineSynthesizesMiniEnglishAndGermanToFile() = withEngine { engine ->
        val cases = listOf(
            "mini:en:eleanor" to "A short English test.",
            "mini:de:lena" to "Guten Morgen aus Deutschland.",
        )
        for ((voiceName, sentence) in cases) {
            val voice = engine.voices.single { it.name == voiceName }
            assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
            val file = File.createTempFile("system-tts-mini-", ".wav", context.cacheDir)
            try {
                synthesize(engine, sentence, file)
                assertNonSilentWav(file)
            } finally {
                file.delete()
            }
        }
    }

    /** Settings have independent defaults, while a named platform voice is still an explicit override. */
    @Test
    fun modelSpecificDefaultsPreserveNanoAndMiniSelections() {
        val language = VoiceLanguage.GERMAN
        val oldModel = SpeechModelPreferences.get(context)
        val oldNano = SystemTtsVoices.default(context, language, SpeechModel.NANO)
        val oldMini = SystemTtsVoices.default(context, language, SpeechModel.MINI)
        val nano = Voice(language, "Paul", SpeechModel.NANO)
        val mini = Voice(language, "Felix", SpeechModel.MINI)
        try {
            SystemTtsVoices.setDefault(context, nano)
            SystemTtsVoices.setDefault(context, mini)
            SpeechModelPreferences.set(context, SpeechModel.MINI)
            assertEquals(mini, SystemTtsVoices.default(context, language))
            assertEquals(nano, SystemTtsVoices.resolve(nano.id))
            withEngine { engine ->
                assertTrue(engine.setLanguage(Locale.GERMANY) >= TextToSpeech.LANG_AVAILABLE)
                assertEquals(mini.id, engine.voice.name)
            }
            SpeechModelPreferences.set(context, SpeechModel.NANO)
            assertEquals(nano, SystemTtsVoices.default(context, language))
        } finally {
            SpeechModelPreferences.set(context, oldModel)
            SystemTtsVoices.setDefault(context, oldNano)
            SystemTtsVoices.setDefault(context, oldMini)
        }
    }

    /** Releasing the idle cached model must not invalidate an already connected Android client. */
    @Test
    fun systemEngineReopensAfterIdleRelease() = withEngine { engine ->
        val voice = engine.voices.single { it.name == "nano:en:eleanor" }
        assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
        val first = File.createTempFile("tts-before-release-", ".wav", context.cacheDir)
        val next = File.createTempFile("tts-after-release-", ".wav", context.cacheDir)
        try {
            synthesize(engine, "The model is loaded and producing audio.", first)
            assertNonSilentWav(first)
            assertTrue(kotlinx.coroutines.runBlocking { context.graph.synthesis.releaseIdleModel() })
            synthesize(engine, "The same client can read after memory reclamation.", next)
            assertNonSilentWav(next)
        } finally {
            first.delete()
            next.delete()
        }
    }

    /** Android's public speak API must report source ranges, not normalized-string offsets. */
    @Test
    fun systemEngineReportsRangesWithoutChangingLibrary() = withEngine { engine ->
        val before = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeout(30_000) {
                context.graph.library.state.first { it.ready }
            }
        }
        val voice = engine.voices.single { it.name == "nano:en:eleanor" }
        assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
        val privateMarker = "zephyr" + java.util.UUID.randomUUID().toString().replace("-", "")
        val text = "  A quiet room.  A quiet room.\nThe reading continues. $privateMarker."
        val expected = SystemTtsRanges.create(text, VoiceLanguage.ENGLISH).map { it.start to it.end }
        val events = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
        val frames = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val finished = CountDownLatch(1)
        val success = AtomicInteger(TextToSpeech.ERROR)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                success.set(TextToSpeech.SUCCESS)
                finished.countDown()
            }
            @Deprecated("Required by Android's legacy callback")
            override fun onError(utteranceId: String?) {
                finished.countDown()
            }
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                events.add(start to end)
                frames.add(frame)
            }
        })
        assertEquals(TextToSpeech.SUCCESS, engine.setPitch(1.25f))
        assertEquals(TextToSpeech.SUCCESS, engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "ranges"))
        assertTrue("Range playback did not finish", finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertEquals(TextToSpeech.SUCCESS, success.get())
        assertEquals(expected, events.toList())
        assertTrue("Pitched range markers must advance", frames.zipWithNext().all { (a, b) -> b > a })
        assertEquals(before, context.graph.library.state.value)
        // Inspect only this disposable instrumentation process's logs, using synthetic text.
        // Never copy external requests or library content into the test output.
        val command = "logcat -d --pid=${android.os.Process.myPid()}"
        val logs = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(logs).bufferedReader().useLines { lines ->
            assertFalse("Synthetic external TTS text leaked into app logs", lines.any { privateMarker in it })
        }
    }

    /** The system's speech-rate setting must change synthesized duration, not merely metadata. */
    @Test
    fun systemEngineHonorsSpeechRate() = withEngine { engine ->
        val voice = engine.voices.single { it.name == "nano:en:eleanor" }
        assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
        val normal = File.createTempFile("tts-normal-", ".wav", context.cacheDir)
        val faster = File.createTempFile("tts-faster-", ".wav", context.cacheDir)
        try {
            val text = "This is a test of the speech rate. The same words should take less time."
            assertEquals(TextToSpeech.SUCCESS, engine.setPitch(1.25f))
            assertEquals(TextToSpeech.SUCCESS, engine.setSpeechRate(1f))
            synthesize(engine, text, normal)
            assertEquals(TextToSpeech.SUCCESS, engine.setSpeechRate(1.5f))
            synthesize(engine, text, faster)
            assertNonSilentWav(normal)
            assertNonSilentWav(faster)
            assertTrue("Faster rate did not shorten audio: ${normal.length()} vs ${faster.length()}",
                faster.length() < normal.length())
        } finally {
            normal.delete()
            faster.delete()
        }
    }

    /** Public system TTS pitch changes actual speech characteristics, not just metadata. */
    @Test
    fun systemEngineHonorsPitchWithoutChangingDuration() = withEngine { engine ->
        val voice = engine.voices.single { it.name == "nano:en:eleanor" }
        assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
        val normal = File.createTempFile("tts-neutral-", ".wav", context.cacheDir)
        val higher = File.createTempFile("tts-higher-", ".wav", context.cacheDir)
        try {
            val text = "The audio reading stays smooth. We hear the same words with a higher voice."
            assertEquals(TextToSpeech.SUCCESS, engine.setPitch(1f))
            synthesize(engine, text, normal)
            assertEquals(TextToSpeech.SUCCESS, engine.setPitch(1.5f))
            synthesize(engine, text, higher)
            assertNonSilentWav(normal)
            assertNonSilentWav(higher)
            assertTrue("Pitch changed duration excessively: ${normal.length()} vs ${higher.length()}",
                kotlin.math.abs(higher.length() - normal.length()) < normal.length() / 10)
            val neutralF0 = medianVoicedPitch(normal)
            val higherF0 = medianVoicedPitch(higher)
            assertTrue("Expected a detectable rise in speech pitch: $neutralF0 vs $higherF0",
                higherF0 > neutralF0 * 1.1)
        } finally {
            normal.delete()
            higher.delete()
        }
    }

    /**
     * Estimate median fundamental frequency over voiced windows using normalized autocorrelation.
     * Reject silence and weak periodicity; choose the first strong local peak to avoid octaves.
     * This covers a short synthetic utterance only, not unbounded library content.
     */
    private fun medianVoicedPitch(file: File): Double {
        val samples = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).apply {
            position(44)
        }.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val estimates = (0 until samples.limit() - PITCH_WINDOW - PITCH_MAX_LAG step PITCH_WINDOW)
            .mapNotNull { start -> voicedPitch(samples, start) }
        assertTrue("Not enough voiced speech windows", estimates.size >= 5)
        return estimates.sorted()[estimates.size / 2]
    }

    /** Reject silent and weakly periodic windows, retaining the first strong local peak. */
    private fun voicedPitch(samples: ShortBuffer, start: Int): Double? {
        val energy = (0 until PITCH_WINDOW).sumOf { samples[start + it].toDouble().let { n -> n * n } }
        if (energy / PITCH_WINDOW < 200.0 * 200.0) return null
        val scores = DoubleArray(PITCH_MAX_LAG + 1)
        for (lag in PITCH_MIN_LAG..PITCH_MAX_LAG) {
            scores[lag] = normalizedCorrelation(samples, start, lag, energy)
        }
        return firstStrongPeak(scores)?.let { 24_000.0 / it }
    }

    /** Choose the first strong local autocorrelation peak rather than a later harmonic. */
    private fun firstStrongPeak(scores: DoubleArray): Int? {
        val strongest = scores.max()
        return if (strongest < 0.78) null else
            (PITCH_MIN_LAG + 1 until PITCH_MAX_LAG).firstOrNull {
                scores[it] >= strongest * 0.96 && scores[it] >= scores[it - 1] && scores[it] >= scores[it + 1]
            }
    }

    /** Compare a voiced window with its delayed copy, normalized for amplitude differences. */
    private fun normalizedCorrelation(samples: ShortBuffer, start: Int, lag: Int, energy: Double): Double {
        var dot = 0.0
        var delayedEnergy = 0.0
        for (i in 0 until PITCH_WINDOW) {
            val a = samples[start + i].toDouble()
            val b = samples[start + i + lag].toDouble()
            dot += a * b
            delayedEnergy += b * b
        }
        return if (delayedEnergy > 0) dot / kotlin.math.sqrt(energy * delayedEnergy) else 0.0
    }

    /** The preference is used by clients that select only a language. */
    @Test
    fun systemEngineUsesConfiguredDefaultVoice() {
        val language = VoiceLanguage.GERMAN
        val previous = SystemTtsVoices.default(context, language)
        try {
            SystemTtsVoices.setDefault(context, Voice(language, "Paul"))
            withEngine { engine ->
                assertTrue(engine.setLanguage(Locale.GERMANY) >= TextToSpeech.LANG_AVAILABLE)
                assertEquals("nano:de:paul", engine.voice.name)
            }
        } finally {
            SystemTtsVoices.setDefault(context, previous)
        }
    }

    /** Stopping an in-flight public API request must leave the engine reusable. */
    @Test
    fun systemEngineStopsAndResumesSynthesis() = withEngine { engine ->
        val voice = engine.voices.single { it.name == "nano:en:eleanor" }
        assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
        assertEquals(TextToSpeech.SUCCESS, engine.setPitch(0.75f))
        val interrupted = File.createTempFile("tts-interrupted-", ".wav", context.cacheDir)
        val next = File.createTempFile("tts-next-", ".wav", context.cacheDir)
        try {
            repeat(3) {
                val firstAudio = CountDownLatch(1)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = Unit
                    @Deprecated("Required by Android's legacy callback")
                    override fun onError(utteranceId: String?) = Unit
                    override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                        if (utteranceId == interrupted.name) firstAudio.countDown()
                    }
                })
                val longText = "This sentence is being read offline by the system engine. ".repeat(LONG_SENTENCES)
                assertEquals(TextToSpeech.SUCCESS,
                    engine.synthesizeToFile(longText, Bundle(), interrupted, interrupted.name))
                assertTrue("No audio arrived before stop", firstAudio.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                assertEquals(TextToSpeech.SUCCESS, engine.stop())
                synthesize(engine, "The next request is working.", next)
                assertNonSilentWav(next)
            }
        } finally {
            interrupted.delete()
            next.delete()
        }
    }

    /** Wait for an actual engine bind before exercising the API, and always disconnect. */
    private fun withEngine(block: (TextToSpeech) -> Unit) {
        val ready = CountDownLatch(1)
        val status = AtomicInteger(TextToSpeech.ERROR)
        val engine = TextToSpeech(context, { result ->
            status.set(result)
            ready.countDown()
        }, context.packageName)
        try {
            assertTrue("TTS initialization timed out", ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertEquals(TextToSpeech.SUCCESS, status.get())
            assertTrue(
                "Lorevelin missing from platform engine list",
                engine.engines.any { it.name == context.packageName },
            )
            block(engine)
        } finally {
            engine.shutdown()
        }
    }

    /** Await the asynchronous public file-synthesis callback rather than guessing a delay. */
    private fun synthesize(engine: TextToSpeech, text: String, file: File) {
        val finished = CountDownLatch(1)
        val status = AtomicInteger(TextToSpeech.ERROR)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == file.name) {
                    status.set(TextToSpeech.SUCCESS)
                    finished.countDown()
                }
            }
            @Deprecated("Required by Android's legacy callback")
            override fun onError(utteranceId: String?) {
                if (utteranceId == file.name) finished.countDown()
            }
        })
        assertEquals(TextToSpeech.SUCCESS, engine.synthesizeToFile(text, Bundle(), file, file.name))
        assertTrue("System TTS synthesis timed out", finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertEquals(TextToSpeech.SUCCESS, status.get())
    }

    /** Verify the platform-produced WAV header and actual speech samples. */
    private fun assertNonSilentWav(file: File) {
        val bytes = file.readBytes()
        assertTrue(bytes.size > MIN_WAV_BYTES)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(24_000, pcm.getInt(24))
        pcm.position(44)
        var peak = 0
        while (pcm.remaining() >= 2) peak = maxOf(peak, kotlin.math.abs(pcm.short.toInt()))
        assertTrue("System TTS produced silence", peak > MIN_PEAK)
    }

    private companion object {
        const val PITCH_WINDOW = 720
        const val PITCH_MIN_LAG = 40
        const val PITCH_MAX_LAG = 320
        const val TIMEOUT_SECONDS = 90L
        const val LONG_SENTENCES = 30
        const val MIN_WAV_BYTES = 2400
        const val MIN_PEAK = 200
    }
}
