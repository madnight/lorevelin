package org.beuke.localreader

import androidx.compose.ui.test.*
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
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasText("German: ${original.name}"))
            compose.onNodeWithText("German: ${original.name}").performClick()
            compose.onNodeWithTag("SystemVoiceList").performScrollToNode(hasText(choice, substring = false))
            compose.onNodeWithText(choice, substring = false).performClick()
            compose.onNodeWithText("German: $choice").assertIsDisplayed()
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
