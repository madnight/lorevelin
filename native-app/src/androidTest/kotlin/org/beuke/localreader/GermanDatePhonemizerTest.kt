package org.beuke.localreader

import android.content.ContextWrapper
import java.io.File
import java.security.MessageDigest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GermanDatePhonemizerTest {
    /** Exercise the native eSpeak frontend, not just string replacement and segmentation. */
    @Test
    fun datePronunciationMatchesTheSpokenOrdinalWithoutSentenceToken() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val phonemizer = EspeakPhonemizer(context)
        val german = VoiceLanguage.GERMAN
        val expected = phonemizer.phonemeText("Am sechsten Dezember", german)
        assertTrue(expected.isNotBlank())
        val actual = phonemizer.phonemeText("Am 6. Dezember", german)
        assertEquals(expected, actual)
        assertFalse(actual.contains('.'))
        assertNotEquals(phonemizer.phonemeText("Am sechs Dezember", german), actual)
        assertEquals(phonemizer.phonemeText("Am sechsten Dezember 2026", german),
            phonemizer.phonemeText("Am 06.12.2026", german))
        assertTrue(phonemizer.phonemeText("Es waren 6. Danach ging er.", german).contains('.'))
    }

    /** Android's locale sentence iterator and system-TTS ranges agree on intact date phrases. */
    @Test
    fun androidSentenceBoundariesPreserveOriginalDateText() {
        val text = "Am 6. Dezember lesen wir das 2. Kapitel. Es waren 6. Danach ging er."
        val german = VoiceLanguage.GERMAN
        val expected = listOf("Am 6. Dezember lesen wir das 2. Kapitel.", "Es waren 6.", "Danach ging er.")
        assertEquals(expected, ReadingPlan.create(text, german).segments.map { it.text })
        val ranges = SystemTtsRanges.create(text, german)
        assertEquals(expected, ranges.map { text.substring(it.start, it.end) })
    }

    /** A cached segment produced by the previous punctuation rules must not be replayed. */
    @Test
    fun oldSpeechPlanCacheIsInvalidated() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "date-cache-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        try {
            val clips = ResumeClipStore(isolated)
            val voice = Voice(VoiceLanguage.GERMAN, "Paul")
            val speech = ResumeSpeech("Am 06.12.2026.")
            val wav = File(root, "source.wav")
            WavWriter(wav).use { it.append(FloatArray(24000) { .2f }) }
            clips.pin("date", voice, speech, PlaybackChunk(0, wav, 1000))
            val oldKey = listOf("speech-plan-v3", speech.pacing.name, speech.pause.name, speech.text)
                .joinToString("\u0000")
            val oldDigest = MessageDigest.getInstance("SHA-256").digest(oldKey.toByteArray())
                .joinToString("") { "%02x".format(it) }
            val metadata = File(root, "resume-audio-v1/clip.json")
            metadata.writeText(JSONObject(metadata.readText()).put("digest", oldDigest).toString())
            assertNull(clips.restore("date", voice, 0, speech, File(root, "restored.wav")))
        } finally {
            root.deleteRecursively()
        }
    }
}
