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
            val expected = VoiceLanguage.entries.flatMap { language ->
                language.voices.map(language::voice)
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
            }
        })
        assertEquals(TextToSpeech.SUCCESS, engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "ranges"))
        assertTrue("Range playback did not finish", finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertEquals(TextToSpeech.SUCCESS, success.get())
        assertEquals(expected, events.toList())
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
        const val TIMEOUT_SECONDS = 90L
        const val LONG_SENTENCES = 30
        const val MIN_WAV_BYTES = 2400
        const val MIN_PEAK = 200
    }
}
