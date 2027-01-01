package org.beuke.localreader

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoicePreviewScreenTest {
    @get:Rule val compose = createAndroidComposeRule<SystemTtsSettingsActivity>()

    /** Run local samples in both languages and guarantee audition never saves settings or documents. */
    @Test
    fun samplesSwitchAndFinishWithoutSelectingVoice() {
        val app = compose.activity.graph
        val english = SystemTtsVoices.default(compose.activity, VoiceLanguage.ENGLISH)
        val german = SystemTtsVoices.default(compose.activity, VoiceLanguage.GERMAN)
        compose.waitUntil(15000) { app.library.state.value.ready }
        val library = app.library.state.value
        toggleVoices(english)
        val first = sample(Voice(VoiceLanguage.ENGLISH, "Eleanor"))
        val second = sample(Voice(VoiceLanguage.ENGLISH, "Martha"))
        scrollToSample(Voice(VoiceLanguage.ENGLISH, "Eleanor"))
        first.performClick()
        compose.waitUntil(10000) { first.onText("Stop sample") }
        scrollToSample(Voice(VoiceLanguage.ENGLISH, "Martha"))
        second.performClick()
        compose.waitUntil(10000) { second.onText("Stop sample") && first.onText("Play sample") }
        second.performClick()
        compose.waitUntil(10000) { second.onText("Play sample") }
        toggleVoices(english)
        toggleVoices(german)
        val anna = sample(Voice(VoiceLanguage.GERMAN, "Anna"))
        scrollToSample(Voice(VoiceLanguage.GERMAN, "Anna"))
        anna.performClick()
        compose.waitUntil(10000) { anna.onText("Stop sample") }
        compose.waitUntil(20000) { anna.onText("Play sample") }
        compose.onNodeWithText("Could not play sample. Try again.").assertDoesNotExist()
        compose.onNodeWithText("Audio focus unavailable.").assertDoesNotExist()
        // An activity that loses its foreground must stop, even during native generation.
        anna.performClick()
        compose.waitUntil(10000) { anna.onText("Stop sample") }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(10000) { anna.onText("Play sample") }
        assertEquals(english, SystemTtsVoices.default(compose.activity, VoiceLanguage.ENGLISH))
        assertEquals(german, SystemTtsVoices.default(compose.activity, VoiceLanguage.GERMAN))
        assertEquals(library, app.library.state.value)
    }

    /** Scroll to a language's stable selector; verify the default remains correct. */
    private fun toggleVoices(voice: Voice) {
        val tag = "DefaultVoice:${voice.language.tag}"
        compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).assertTextContains(voice.name, substring = true).performClick()
    }

    /** Expanded English choices can extend below the fold on small screens. */
    private fun scrollToSample(voice: Voice) {
        compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("VoiceSample:${voice.id}"))
    }

    private fun sample(voice: Voice) = compose.onNodeWithTag("VoiceSample:${voice.id}")

    private fun SemanticsNodeInteraction.onText(text: String): Boolean =
        runCatching { assertTextEquals(text); true }.getOrDefault(false)
}
