package org.beuke.localreader

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
@OptIn(ExperimentalTestApi::class)
class ComposeReaderTest {
    // Queue composition effects until the test clock runs them, rather than resume on an IO emitter.
    @get:Rule val compose = createAndroidComposeRule<ReaderActivity>(effectContext = StandardTestDispatcher())

    /** Opening About exposes the version declared by the installed APK. */
    @Test
    @Suppress("DEPRECATION")
    fun aboutShowsInstalledVersion() {
        val context = compose.activity
        val version = requireNotNull(
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        )
        compose.onNodeWithTag("LibraryList").performScrollToNode(hasText("About & licenses"))
        compose.onNodeWithText("About & licenses").performClick()
        compose.onNodeWithText("About Lorevelin").assertIsDisplayed()
        compose.onNodeWithText("Version $version").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("About Lorevelin").assertDoesNotExist()
    }

    /** Transcription is a primary destination, not an article import option. */
    @Test
    fun transcribeTabOpensSeparateScreen() {
        compose.onNodeWithTag("TranscribeTab").assertIsDisplayed()
        compose.onNodeWithText("Add", substring = false).performClick()
        compose.onNodeWithText("Transcribe audio").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("TranscribeTab").performClick()
        val record = compose.onNodeWithText("Record speech")
        compose.waitUntil(15000) { record.isDisplayed() }
        record.assertIsDisplayed()
        compose.onNodeWithTag("LibraryTab").performClick()
        val library = compose.onNodeWithText("Your library")
        compose.waitUntil(15000) { library.isDisplayed() }
        library.assertIsDisplayed()
    }

    /** Cancel must discard the draft title and text, and unrelated import modes stay disabled. */
    @Test
    fun cancelledImportDoesNotLeakDraftIntoNextImport() {
        compose.onNodeWithText("Add", substring = false).performClick()
        compose.onNodeWithText("Pasted text").performClick()
        compose.onNodeWithText("Title (optional)").performTextInput("Discard this title")
        compose.onNodeWithText("Text", substring = false).performTextInput("Discard this body")
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Add", substring = false).performClick()
        compose.onNodeWithText("Article URL").performClick()
        compose.onAllNodesWithText("Add", substring = false).onLast().assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Add", substring = false).performClick()
        compose.onNodeWithText("Pasted text").performClick()
        compose.onNodeWithText("Discard this title").assertDoesNotExist()
        compose.onNodeWithText("Discard this body").assertDoesNotExist()
        compose.onAllNodesWithText("Add", substring = false).onLast().assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
    }

    @Test
    fun openingLongArticleShowsSavedWindow() {
        val library = compose.activity.graph.library
        val article = runBlocking {
            library.add(
                ImportedArticle("Window fixture", "Paragraph\n".repeat(200), VoiceLanguage.ENGLISH)
            )
        }
        try {
            runBlocking { library.checkpoint(article.id, 0.75, activate = false) }
            compose.waitUntil(15000) {
                compose
                    .onAllNodesWithText("75%", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty() &&
                    compose
                        .onAllNodesWithText("In progress", useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
            }
            compose.onNodeWithText(article.title).performClick()
            compose.waitUntil(15000) {
                compose
                    .onAllNodesWithText("Sentence 151 of 200", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithTag("ReaderBody").performScrollToNode(hasText("101–200 / 200"))
            compose.onNodeWithText("101–200 / 200").assertIsDisplayed()
            // Once pinned, the player should retain a 15 dp gap above its card.
            val body = compose.onNodeWithTag("ReaderBody")
            body.performScrollToIndex(10)
            val player = compose.onNodeWithTag("ReaderPlayerCard")
            player.assertIsDisplayed()
            val gap = player.fetchSemanticsNode().boundsInRoot.top -
                body.fetchSemanticsNode().boundsInRoot.top
            val expectedGap = 15f * compose.activity.resources.displayMetrics.density
            check(kotlin.math.abs(gap - expectedGap) <= 1f) {
                "Pinned player gap: $gap px, expected $expectedGap px"
            }
        } finally {
            runBlocking { library.delete(article.id) }
        }
    }

    @Test
    fun addTextEstimatedDurationAndDeleteFromLibrary() {
        compose.waitUntil(15000) {
            compose.onAllNodesWithText("Add", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Add", substring = false).performClick()
        compose.onNodeWithText("Pasted text").performClick()
        compose.onNodeWithText("Title (optional)").performTextInput("Native UI fixture")
        compose
            .onNodeWithText("Text", substring = false)
            .performTextInput("the word and the article ".repeat(30))
        compose.onAllNodesWithText("Add", substring = false).onLast().performClick()
        val duration = compose.onNodeWithText("0:00 / 1:00", useUnmergedTree = true)
        compose.waitUntil(15000) { duration.isDisplayed() }
        compose.onNodeWithText("Native UI fixture", useUnmergedTree = true).assertIsDisplayed()
        duration.assertIsDisplayed()
        checkPlaybackOptions()
        compose.waitUntil(15000) {
            compose
                .onAllNodesWithText("Preparing text", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty()
        }
        // All reader action labels must remain horizontal on a narrow phone.
        for (label in listOf("Download WAV", "Mark complete", "Remove article")) {
            compose.onNodeWithTag("ReaderBody").performScrollToNode(hasText(label))
            val node = compose.onNodeWithText(label, useUnmergedTree = true)
            node.assertIsDisplayed()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            check(bounds.width > bounds.height) {
                "Wrapped or clipped reader action: $label ($bounds)"
            }
        }
        compose.onNodeWithTag("ReaderBody").performScrollToIndex(0)
        compose.waitUntil(15000) {
            compose
                .onAllNodesWithText(
                    "the word and the article",
                    substring = true,
                    useUnmergedTree = true,
                )
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        capture("native-reader.png")
        compose.onNodeWithText("Library", substring = false).performClick()
        compose.onNodeWithText("Native UI fixture").assertExists()
        compose.onNodeWithText("1:00 total", useUnmergedTree = true).assertIsDisplayed()
        capture("native-library.png")
        compose.onNodeWithText("Native UI fixture").performTouchInput { longClick() }
        compose.onNodeWithText("Remove article", substring = false).performClick()
        compose.onNodeWithText("Delete article?").assertExists()
        compose.onAllNodesWithText("Delete", substring = false).onLast().performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Native UI fixture").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun favoriteFromLibraryMenuAndFilter() {
        val library = compose.activity.graph.library
        val pinned = runBlocking {
            library.add(ImportedArticle("Favorite UI fixture", "A favorite body.", VoiceLanguage.ENGLISH))
        }
        val regular = runBlocking {
            library.add(ImportedArticle("Regular UI fixture", "Another body.", VoiceLanguage.ENGLISH))
        }
        try {
            compose.onNodeWithTag("LibraryList").performScrollToNode(hasText(pinned.title))
            compose.onNodeWithText(pinned.title).performTouchInput { longClick() }
            compose.onNodeWithText("Add to favorites").performClick()
            compose.waitUntil(15000) { library.state.value.articles.first { it.id == pinned.id }.favorite }
            compose.onNodeWithTag("LibraryList").performScrollToIndex(0)
            compose.onNodeWithText("Favorites", substring = false).performClick()
            compose.onNodeWithTag("LibraryList").performScrollToNode(hasText(pinned.title))
            compose.onNodeWithText(pinned.title).assertIsDisplayed()
            compose.onNodeWithText(regular.title).assertDoesNotExist()
            compose.onNodeWithText(pinned.title).performTouchInput { longClick() }
            compose.onNodeWithText("Remove from favorites").performClick()
            compose.waitUntil(15000) { compose.onAllNodesWithText(pinned.title).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("All", substring = false).performClick()
            compose.onNodeWithTag("LibraryList").performScrollToNode(hasText(pinned.title))
            compose.onNodeWithText(pinned.title).assertIsDisplayed()
        } finally {
            runBlocking { library.delete(pinned.id); library.delete(regular.id) }
        }
    }

    /** Check service-owned speed, adjusted time and sleep timer; restore settings for later tests. */
    private fun checkPlaybackOptions() {
        compose.onNodeWithTag("ReaderBody").performScrollToNode(hasText("Speed 1.0×"))
        compose.onNodeWithText("Speed 1.0×").performClick()
        compose.onNodeWithText("1.5×", substring = false).performClick()
        compose.waitUntil(15000) { compose.onNodeWithText("0:00 / 0:40", useUnmergedTree = true).isDisplayed() }
        compose.onNodeWithText("Sleep timer").performClick()
        compose.onNodeWithText("15 min", substring = false).performClick()
        compose.waitUntil(15000) { compose.onNodeWithText("Sleep 15 min").isDisplayed() }
        compose.onNodeWithText("Sleep 15 min").performClick()
        compose.onNodeWithText("Off").performClick()
        compose.onNodeWithText("Speed 1.5×").performClick()
        compose.onNodeWithText("1.0×", substring = false).performClick()
        compose.waitUntil(15000) { compose.onNodeWithText("0:00 / 1:00", useUnmergedTree = true).isDisplayed() }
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
}
