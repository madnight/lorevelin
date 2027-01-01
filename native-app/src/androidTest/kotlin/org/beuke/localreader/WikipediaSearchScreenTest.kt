package org.beuke.localreader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class WikipediaSearchScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ReaderActivity>()

    /** The dedicated library action and the existing Add menu both expose Wikipedia import. */
    @Test
    fun wikipediaSearchCanBeOpenedWithoutLeavingLibrary() {
        compose.waitUntil(15000) { compose.activity.graph.library.state.value.ready }
        compose.onNodeWithTag("WikipediaSearch").assertIsDisplayed().performClick()
        compose.onNodeWithText("Find a Wikipedia article").assertIsDisplayed()
        compose.onNodeWithTag("WikipediaQuery").performTextInput("Ca")
        compose.onNodeWithText("Type at least 3 characters").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("WikipediaQuery").assertDoesNotExist()
        compose.onNodeWithText("Add", substring = false).performClick()
        compose.onNodeWithTag("AddWikipedia").performClick()
        compose.onNodeWithTag("WikipediaQuery").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
    }
}

@RunWith(AndroidJUnit4::class)
class WikipediaSearchDialogTest {
    @get:Rule val compose = createComposeRule()

    /** Use deterministic search responses offline; tapping a hit passes its exact URL to import. */
    @Test
    fun suggestionsRefreshAndSelectionCallsTheImporterWithTheChosenArticleUrl() {
        val english = VoiceLanguage.ENGLISH
        val german = VoiceLanguage.GERMAN
        val selection = AtomicReference<String?>()
        val dialogOpen = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (dialogOpen.value) WikipediaSearchDialog(
                    initialLanguage = english,
                    preferred = setOf(english, german),
                    onDismiss = { dialogOpen.value = false },
                    onSelect = { url -> selection.set(url); dialogOpen.value = false },
                    lookup = { language, query ->
                        List(3) { index ->
                            WikipediaSuggestion(
                                "${language.tag} ${query} ${index + 1}", null,
                                "https://${language.tag}.wikipedia.org/wiki/Caesar_${index + 1}"
                            )
                        }
                    },
                )
            }
        }
        compose.onNodeWithTag("WikipediaQuery").performTextInput("Cae")
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("WikipediaSuggestion:2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("en Cae 1").assertExists()
        compose.onNodeWithText("en Cae 3").assertExists()
        compose.onNodeWithTag("WikipediaQuery").performTextReplacement("Caesar")
        compose.waitUntil(10000) { compose.onAllNodesWithText("en Caesar 1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("en Cae 1").assertDoesNotExist()
        compose.onNodeWithTag("WikipediaLanguage").performClick()
        compose.onNodeWithText("German", substring = false).performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithText("de Caesar 1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("en Caesar 1").assertDoesNotExist()
        compose.onNodeWithTag("WikipediaSuggestion:0").performClick()
        assertEquals("https://de.wikipedia.org/wiki/Caesar_1", selection.get())
        compose.onNodeWithTag("WikipediaQuery").assertDoesNotExist()
    }
}
