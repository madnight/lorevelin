package org.beuke.localreader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VoicePreviewTest {
    @Test
    fun samplesCoverEveryBundledLanguageAndAreBounded() {
        val samples = VoiceLanguage.entries.map(::voiceSample)
        assertEquals(VoiceLanguage.entries.size, samples.toSet().size)
        assertTrue(samples.all { it.isNotBlank() && it.length <= 160 })
    }

    @Test
    fun rapidSwitchingCancelsPreviousAndStopReleasesPlayback() = runBlocking {
        val en = Voice(VoiceLanguage.ENGLISH, "Eleanor")
        val de = Voice(VoiceLanguage.GERMAN, "Anna")
        val entered = mutableListOf<Voice>()
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        var active = 0
        val preview = VoicePreviewController(this) { voice ->
            check(++active == 1) { "Overlapping sample playback" }
            entered += voice
            if (voice == en) firstEntered.complete(Unit) else secondEntered.complete(Unit)
            try { awaitCancellation() } finally { active-- }
        }
        preview.toggle(en)
        firstEntered.await()
        preview.toggle(de)
        secondEntered.await()
        assertEquals(listOf(en, de), entered)
        assertEquals(VoicePreviewState.Active(de), preview.state.value)
        preview.toggle(de)
        yield()
        assertEquals(0, active)
        assertEquals(VoicePreviewState.Idle, preview.state.value)
    }

    @Test
    fun playbackFailureIsRecoverable() = runBlocking {
        val voice = Voice(VoiceLanguage.ENGLISH, "Eleanor")
        var attempts = 0
        val preview = VoicePreviewController(this) {
            if (++attempts == 1) throw java.io.IOException()
        }
        preview.toggle(voice)
        yield()
        assertTrue(preview.state.value is VoicePreviewState.Failed)
        preview.toggle(voice)
        yield()
        assertEquals(VoicePreviewState.Idle, preview.state.value)
    }
}
