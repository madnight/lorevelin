package org.beuke.localreader

import android.app.Instrumentation
import android.content.ComponentName
import android.os.Bundle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class ReaderFollowScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ReaderActivity>()
    private val app get() = compose.activity.graph
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val body get() = compose.onNodeWithTag("ReaderBody")
    private val attached = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Following playback")
    private val detached = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Manual scrolling")

    @Test
    fun manualDragThenResumeReturnsToActualLinesDeepInsideTheSameParagraph() {
        withFixture("Deep paragraph follow fixture", fixtureText(90, " "), ReaderSegmentation.ICU) { a, plan, c ->
            seek(c, a, plan, 65)
            openArticle(a)
            awaitActiveVisible(plan)
            val actual = app.playback.value
            val persisted = app.library.state.value.articles.first { it.id == a.id }.progress

            // Move away from the highlight but keep the paused playback position unchanged.
            repeat(3) {
                body.performTouchInput {
                    swipe(Offset(center.x, height * .60f), Offset(center.x, height * .90f), 300)
                }
            }
            body.assert(detached)
            assertEquals(actual.index, app.playback.value.index)
            assertEquals(persisted, app.library.state.value.articles.first { it.id == a.id }.progress, .00001)
            assertFalse(runCatching { assertActiveVisible(plan); true }.getOrDefault(false))

            // Resume the same service item, not the paragraph start or a stale disk checkpoint.
            compose.onNodeWithText("Resume", substring = false).performClick()
            body.assert(attached)
            compose.waitUntil(15000) { app.playback.value.playing }
            awaitActiveVisible(plan)
        }
    }

    @Test
    fun followsAcrossPagesAndRespectsManualBrowsingWhenBackgrounded() {
        withFixture("Window follow fixture", fixtureText(250, "\n"), ReaderSegmentation.ICU) { a, plan, c ->
            seek(c, a, plan, 99)
            openArticle(a)
            awaitActiveVisible(plan)
            // A real media-item change across page boundaries while backgrounded must catch up.
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            c.send(ReaderCommands.STEP, Bundle().apply { putInt("delta", 1) })
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(100, app.playback.value.index)
            awaitActiveVisible(plan)

            manualPreviousPage()
            assertEquals(100, app.playback.value.index)
            // An explicit step command also reattaches after the service accepts its new position.
            compose.onNodeWithContentDescription("Next sentence").performClick()
            compose.waitUntil(15000) { app.playback.value.index == 101 }
            awaitActiveVisible(plan)
            body.assert(attached)

            manualPreviousPage()
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            c.send(ReaderCommands.STEP, Bundle().apply { putInt("delta", 1) })
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(15000) { runCatching { body.assert(detached); true }.getOrDefault(false) }
            assertEquals(102, app.playback.value.index)
            compose.onNodeWithTag("ReaderParagraph:102", useUnmergedTree = true).assertDoesNotExist()
            body.performScrollToNode(hasText("Resume", substring = false))
            compose.onNodeWithText("Resume", substring = false).performClick()
            body.assert(attached)
            awaitActiveVisible(plan)
            backToLibrary()
            openArticle(a)
            awaitActiveVisible(plan)
        }
    }

    @Test
    fun satUsesTheActiveBlockIndexAfterSwitchingArticlesAndPreference() {
        val other = runBlocking {
            app.library.add(ImportedArticle(
                "Other article fixture", "This is a distinct unread article.", VoiceLanguage.ENGLISH,
            ))
        }
        try {
            withFixture("SaT follow fixture", fixtureText(12, "\n"), ReaderSegmentation.SAT) { a, plan, c ->
                seek(c, a, plan, 8)
                openArticle(a)
                awaitActiveVisible(plan)
                app.setReaderSegmentation(ReaderSegmentation.ICU)
                assertEquals(ReaderSegmentation.SAT, app.playback.value.segmentation)
                backToLibrary()
                openArticle(other)
                compose.onAllNodes(
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current reading passage 9"),
                    useUnmergedTree = true,
                ).assertCountEquals(0)
                backToLibrary()
                openArticle(a)
                awaitActiveVisible(plan)
            }
        } finally {
            runBlocking { app.library.delete(other.id) }
        }
    }

    /** Exercise the real service with a controlled paused media item, not a fake progress value. */
    private fun seek(controller: FollowTestSession, article: Article, plan: ReadingPlan, index: Int) {
        controller.send(ReaderCommands.SEEK, Bundle().apply {
            putString("id", article.id)
            putDouble("progress", plan.progress(Position(index, 0.0)))
            putBoolean("play", false)
        })
        assertEquals(index, app.playback.value.index)
        assertFalse(app.playback.value.playing)
    }

    private fun manualPreviousPage() {
        // Position the pinned player itself at the viewport start. Scrolling directly to
        // Previous would put that row behind the sticky surface, despite it being composed.
        body.performScrollToIndex(1)
        val previous = compose.onNodeWithText("Previous", substring = false)
        val playerBottom = compose.onNodeWithTag("ReaderPlayerCard").fetchSemanticsNode().boundsInRoot.bottom
        val buttonBounds = previous.fetchSemanticsNode().boundsInRoot
        assertTrue("Previous must be below the pinned player", buttonBounds.center.y > playerBottom)
        previous.performClick()
        body.assert(detached)
    }

    private fun openArticle(a: Article) {
        val list = compose.onNodeWithTag("LibraryList")
        list.performScrollToNode(hasText(a.title))
        compose.onNodeWithText(a.title).performClick()
        body.assertExists()
    }

    private fun backToLibrary() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(15000) { compose.onAllNodesWithTag("LibraryList").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitActiveVisible(plan: ReadingPlan) {
        compose.waitUntil(20000) { runCatching { assertActiveVisible(plan); true }.getOrDefault(false) }
        if (!app.playback.value.playing) assertActiveVisible(plan)
    }

    /** Verify the highlighted sentence/block's real text-line bounds, including sticky occlusion. */
    private fun assertActiveVisible(plan: ReadingPlan) {
        val snapshot = app.playback.value
        assertEquals(plan.mode, snapshot.segmentation)
        val paragraph = visibleParagraphs(plan.segments, readerWindowStart(snapshot.index))
            .single { snapshot.index in it.first().index..it.last().index }
        val node = compose.onNodeWithTag("ReaderParagraph:${paragraph.first().index}", useUnmergedTree = true)
        node.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "Current reading passage ${snapshot.index + 1}",
        ))
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val line = readerLineBounds(layouts.first(), requireNotNull(readerSegmentRange(paragraph, snapshot.index)))
        val top = node.fetchSemanticsNode().positionInRoot.y + line.top
        val bottom = node.fetchSemanticsNode().positionInRoot.y + line.bottom
        val playerBottom = compose.onNodeWithTag("ReaderPlayerCard").fetchSemanticsNode().boundsInRoot.bottom
        val viewportBottom = body.fetchSemanticsNode().boundsInRoot.bottom
        check(top >= playerBottom - 2f && bottom <= viewportBottom + 2f) {
            "Passage ${snapshot.index}: lines $top–$bottom, player bottom $playerBottom, viewport $viewportBottom"
        }
    }

    private fun withFixture(
        title: String, text: String, mode: ReaderSegmentation,
        action: (Article, ReadingPlan, FollowTestSession) -> Unit,
    ) {
        val graph = app
        val original = graph.readerSegmentation.value
        val article = runBlocking { graph.library.add(ImportedArticle(title, text, VoiceLanguage.ENGLISH)) }
        val controller = FollowTestSession(instrument)
        try {
            graph.setReaderSegmentation(mode)
            ReadingPlan.create(text, VoiceLanguage.ENGLISH, mode).use { action(article, it, controller) }
        } finally {
            if (graph.playback.value.articleId == article.id) controller.send(ReaderCommands.CLOSE, Bundle.EMPTY)
            controller.close()
            runBlocking { graph.library.delete(article.id) }
            graph.setReaderSegmentation(original)
        }
    }
}

/** A separate trusted controller drives deterministic media transitions in the instrumented reader. */
@UnstableApi
private class FollowTestSession(private val instrument: Instrumentation) : AutoCloseable {
    private val controller = connect()

    private fun connect(): MediaController {
        val context = instrument.targetContext
        lateinit var connected: ListenableFuture<MediaController>
        instrument.runOnMainSync {
            connected = MediaController.Builder(
                context, SessionToken(context, ComponentName(context, ReadingService::class.java))
            ).buildAsync()
        }
        return connected.get(30, TimeUnit.SECONDS)
    }

    fun send(kind: SessionCommand, args: Bundle) {
        lateinit var response: ListenableFuture<SessionResult>
        instrument.runOnMainSync { response = controller.sendCustomCommand(kind, args) }
        assertEquals(0, response.get(60, TimeUnit.SECONDS).resultCode)
    }

    override fun close() { instrument.runOnMainSync { controller.release() } }
}

private fun fixtureText(count: Int, separator: String) = (1..count).joinToString(separator) {
    "Passage $it describes the quiet forest and the long winding path beside the river."
}
