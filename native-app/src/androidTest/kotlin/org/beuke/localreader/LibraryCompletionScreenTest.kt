package org.beuke.localreader

import android.content.ComponentName
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class LibraryCompletionScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ReaderActivity>()
    private val app get() = compose.activity.graph
    private val fixtureBody = "The library is a quiet place. A reader opens a book and enjoys the story. ".repeat(60)

    /** Normal tap opens an article; its menu completes it and moves it to the Completed filter. */
    @Test
    fun markFromLibraryPersistsCompletionAndKeepsFavorite() {
        val article = fixture("Library completion fixture")
        try {
            runBlocking {
                app.library.checkpoint(article.id, .37, activate = false)
                app.library.setFavorite(article.id, true)
            }
            scrollToArticle(article)
            compose.onNodeWithText(article.title).performClick()
            compose.onNodeWithTag("ReaderBody").assertIsDisplayed()
            assertFalse(storedArticle(article).complete)
            compose.onNodeWithText("Library", substring = false).performClick()
            compose.onNodeWithTag("LibraryList").performScrollToIndex(0)
            compose.onNodeWithTag("LibraryFilter:1").performClick()
            scrollToArticle(article)
            compose.onNodeWithText(article.title).performTouchInput { longClick() }
            markFromOpenMenu(article)
            compose.onNodeWithText(article.title).assertDoesNotExist()
            compose.onNodeWithTag("LibraryList").performScrollToIndex(0)
            compose.onNodeWithTag("LibraryFilter:2").performClick()
            scrollToArticle(article)
            compose.onNodeWithTag("LibraryCard:${article.id}").assertTextContains("100%")
            assertTrue(storedArticle(article).favorite)
            assertPersisted(article)
            openMenu(article)
            compose.onNodeWithText("Mark as completed").assertDoesNotExist()
            compose.onNodeWithText("Remove from favorites").assertIsDisplayed()
            compose.onNodeWithText("Remove article").assertIsDisplayed()
        } finally {
            runBlocking { app.library.delete(article.id) }
        }
    }

    /** Marking an unrelated item leaves playback alone; marking the active one stops it. */
    @Test
    fun completionStopsOnlyTheMatchingActiveArticle() {
        val other = fixture("Unrelated completion fixture")
        val playing = fixture("Playing completion fixture")
        try {
            scrollToArticle(playing)
            compose.onNodeWithText(playing.title).performClick()
            compose.onNodeWithTag("ReaderBody").performScrollToNode(hasText("Listen"))
            compose.waitUntil(15000) {
                compose.onAllNodes(hasText("Listen") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Listen", substring = false).performClick()
            compose.waitUntil(60000) {
                app.playback.value.articleId == playing.id && app.playback.value.playing
            }
            // Following may move the scrollable heading out of view. Android Back remains available.
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag("LibraryList").assertExists()

            openMenu(other)
            markFromOpenMenu(other)
            compose.waitUntil(15000) {
                app.playback.value.articleId == playing.id && app.playback.value.playing
            }
            assertFalse(storedArticle(playing).complete)
            assertEquals(playing.id, app.library.state.value.lastId)

            openMenu(playing)
            markFromOpenMenu(playing)
            compose.waitUntil(15000) { app.playback.value.articleId == null && !app.playback.value.playing }
            assertPersisted(playing)
            assertPersisted(other)
        } finally {
            closeFixturePlayback(playing)
            runBlocking { app.library.delete(playing.id); app.library.delete(other.id) }
        }
    }

    private fun fixture(title: String) = runBlocking {
        app.library.add(ImportedArticle(title, fixtureBody, VoiceLanguage.ENGLISH))
    }

    private fun storedArticle(article: Article) = app.library.state.value.articles.first { it.id == article.id }

    private fun scrollToArticle(article: Article) {
        compose.onNodeWithTag("LibraryList").performScrollToNode(hasText(article.title))
    }

    private fun openMenu(article: Article) {
        scrollToArticle(article)
        compose.onNodeWithTag("ArticleActions:${article.id}").performClick()
    }

    private fun markFromOpenMenu(article: Article) {
        compose.onNodeWithText("Mark as completed").assertIsDisplayed().performClick()
        compose.waitUntil(15000) { storedArticle(article).complete }
        assertEquals(1.0, storedArticle(article).progress, 0.00001)
    }

    /** Read the committed AtomicFile's base index, not just the observed Compose state. */
    private fun assertPersisted(article: Article) {
        val index = File(compose.activity.filesDir, "library-v2/index.json")
        val articles = JSONObject(index.readText()).getJSONArray("articles")
        val saved = (0 until articles.length()).map(articles::getJSONObject).single {
            it.getString("id") == article.id
        }
        assertTrue(saved.getBoolean("complete"))
        assertEquals(1.0, saved.getDouble("progress"), 0.00001)
        assertEquals(storedArticle(article).favorite, saved.getBoolean("favorite"))
    }

    /** On assertion failure, stop our own test playback before deleting its library fixture. */
    private fun closeFixturePlayback(article: Article) {
        if (app.playback.value.articleId != article.id) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        lateinit var connected: ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            connected = MediaController.Builder(
                context, SessionToken(context, ComponentName(context, ReadingService::class.java))
            ).buildAsync()
        }
        val controller = connected.get(30, TimeUnit.SECONDS)
        try {
            lateinit var closed: ListenableFuture<SessionResult>
            instrumentation.runOnMainSync {
                closed = controller.sendCustomCommand(ReaderCommands.CLOSE, Bundle.EMPTY)
            }
            assertEquals(0, closed.get(30, TimeUnit.SECONDS).resultCode)
        } finally {
            instrumentation.runOnMainSync { controller.release() }
        }
    }
}
