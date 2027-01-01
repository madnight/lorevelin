package org.beuke.localreader

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.platform.LocalContext
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptionActionsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** The input indicator tracks actual level history and distinguishes silence. */
    @Test
    fun quietAndActiveMicrophoneStatesAreVisible() {
        val levels = MutableStateFlow(List(40) { 0f })
        compose.setContent {
            LorevelinTheme(false) { MicrophoneWaveform(levels) }
        }
        compose.onNodeWithTag("MicrophoneWaveform").assertIsDisplayed()
        compose.onNodeWithContentDescription("Microphone input: quiet").assertExists()
        compose.runOnIdle { levels.value = List(40) { if (it == 39) 0.6f else 0f } }
        compose.onNodeWithContentDescription("Microphone input: audio detected").assertExists()
        compose.runOnIdle { levels.value = List(40) { 0f } }
        compose.onNodeWithContentDescription("Microphone input: quiet").assertExists()
    }

    /** The explicit clipboard action copies the complete text, not the bounded display tail. */
    @Test
    fun copyUsesFullTranscriptAndMarksItSensitive() {
        val full = "Private beginning " + "words ".repeat(1200) + "ending"
        var copied = false
        lateinit var clipboard: ClipboardManager
        compose.setContent {
            val context = LocalContext.current
            clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
            LorevelinTheme(false) {
                TranscriptionScreen(
                    TranscriptionState(characters = full.length, preview = full.takeLast(4000)),
                    null, MutableStateFlow(emptyList()),
                    onLanguage = {}, onRecord = {}, onFile = {}, onStop = {}, onCancel = {},
                    onSave = {}, onClear = {}, onClose = {},
                    onCopy = { copied = copyTranscriptToClipboard(context, full) },
                )
            }
        }
        // Android blocks clipboard reads from activities without window focus.
        compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
        compose.onNodeWithText("Copy to clipboard").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
        compose.runOnIdle {
            assertTrue(copied)
            assertEquals(full, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            val sensitive = clipboard.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE")
            assertEquals(true, sensitive)
            if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
        }
    }
}
