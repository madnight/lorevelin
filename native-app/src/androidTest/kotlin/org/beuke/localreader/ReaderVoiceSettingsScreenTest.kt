package org.beuke.localreader

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class ReaderVoiceSettingsScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ReaderActivity>()

    /** Select a default through the library settings, then import prose in the corresponding language. */
    @Test
    fun settingsDefaultReachesNewArticle() {
        val context = compose.activity
        val language = VoiceLanguage.GERMAN
        val original = SystemTtsVoices.default(context, language)
        val choice = if (original.name == "Paul") "Mia" else "Paul"
        val title = "German default voice fixture"
        val library = context.graph.library
        try {
            compose.onNodeWithTag("VoiceSettings").performClick()
            compose.onNodeWithText("Voice settings").assertIsDisplayed()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("DefaultVoice:de"))
            compose.onNodeWithTag("DefaultVoice:de").assertTextContains(original.name, substring = true).performClick()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasText(choice, substring = false))
            compose.onNodeWithText(choice, substring = false).performClick()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("DefaultVoice:de"))
            compose.onNodeWithTag("DefaultVoice:de").assertTextContains(choice, substring = true).assertIsDisplayed()
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithText("Your library").assertIsDisplayed()
            compose.onNodeWithText("Add", substring = false).performClick()
            compose.onNodeWithText("Pasted text").performClick()
            compose.onNodeWithText("Title (optional)").performTextInput(title)
            compose.onNodeWithText("Text", substring = false)
                .performTextInput("Das ist ein Text und die Stimme ist für diesen Artikel.")
            compose.onAllNodesWithText("Add", substring = false).onLast().performClick()
            compose.waitUntil(15000) {
                library.state.value.articles.any { it.title == title }
            }
            compose.onNodeWithText("$choice · German").assertIsDisplayed()
            assertEquals(Voice(language, choice).id, library.state.value.articles.first { it.title == title }.voice)
        } finally {
            SystemTtsVoices.setDefault(context, original)
            runBlocking {
                library.state.value.articles.filter { it.title == title }.forEach { library.delete(it.id) }
            }
        }
    }

    /** The redesigned settings expose separate, persistent controls and a scrollable card layout. */
    @Test
    fun settingsCardsKeepIndependentLanguageAndPacingChoices() {
        val context = compose.activity
        val original = ReaderVoicePreferences.preferredLanguages(context)
        val pacing = PausePreferences.get(context)
        val german = VoiceLanguage.GERMAN
        val selected = SystemTtsVoices.default(context, german)
        try {
            ReaderVoicePreferences.setPreferredLanguages(context, setOf(german))
            compose.onNodeWithTag("VoiceSettings").performClick()
            compose.onNodeWithText("Voice settings").assertIsDisplayed()
            compose.onNodeWithTag("SettingsPacing").assertExists()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("PausePacing:SHORT"))
            compose.onNodeWithTag("PausePacing:SHORT").performClick().assertIsSelected()
            assertEquals(PausePacing.SHORT, PausePreferences.get(context))
            capture("native-settings.png")
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("PreferredLanguage:de"))
            compose.onNodeWithTag("PreferredLanguage:de").assertIsOn().performClick().assertIsOff()
            assertEquals(emptySet<VoiceLanguage>(), ReaderVoicePreferences.preferredLanguages(context))
            assertEquals(selected, SystemTtsVoices.default(context, german))
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("DefaultVoice:de"))
            compose.onNodeWithTag("DefaultVoice:de").performClick()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("VoiceChoice:${selected.id}"))
            compose.onNodeWithTag("VoiceChoice:${selected.id}").assertIsSelected()
            compose.onNodeWithTag("VoiceSample:${selected.id}").assertExists()
            capture("native-settings-voices.png")
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithTag("VoiceSettings").performClick()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasTestTag("PreferredLanguage:de"))
            compose.onNodeWithTag("PreferredLanguage:de").assertIsOff()
            compose.onNodeWithTag("DefaultVoice:de").assertTextContains(selected.name, substring = true)
            compose.onNodeWithText("Done").performClick()
        } finally {
            ReaderVoicePreferences.setPreferredLanguages(context, original)
            PausePreferences.set(context, pacing)
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrument.uiAutomation.takeScreenshot() ?: error("No screenshot")
        try {
            File(instrument.targetContext.cacheDir, name).outputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Preferred languages shorten the picker without preventing a detected or other language. */
    @Test
    fun preferredLanguagesFilterThePickerButShowAllRestoresChoices() {
        val context = compose.activity
        val original = ReaderVoicePreferences.preferredLanguages(context)
        val library = context.graph.library
        val title = "Preferred language fixture"
        try {
            ReaderVoicePreferences.setPreferredLanguages(context, setOf(VoiceLanguage.GERMAN))
            val article = runBlocking {
                library.add(ImportedArticle(title, "Bonjour, le texte est en français.", VoiceLanguage.FRENCH))
            }
            compose.onNodeWithText(title).performClick()
            val voice = Voice.resolve(article.voice, article.language)
            compose.onNodeWithText("${voice.name} · French").performClick()
            compose.onNodeWithText("Show all languages").assertIsDisplayed()
            compose.onNodeWithText("Sofia · Spanish").assertDoesNotExist()
            compose.onNodeWithText("Show all languages").performClick()
            compose.onNodeWithText("Sofia · Spanish").assertExists()
        } finally {
            ReaderVoicePreferences.setPreferredLanguages(context, original)
            runBlocking {
                library.state.value.articles.filter { it.title == title }.forEach { library.delete(it.id) }
            }
        }
    }
}
