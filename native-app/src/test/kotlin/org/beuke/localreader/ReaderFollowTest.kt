package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class ReaderFollowTest {
    private val article = "reader-fixture"
    private val text = "First sentence.\nSecond sentence.\nLast sentence."
    private val icu = ReadingPlan.create(text, VoiceLanguage.ENGLISH)

    @Test
    fun currentAnchorUsesTheServiceIndexAndMatchingPlanMode() {
        val active = PlaybackSnapshot(articleId = article, index = 2, progress = 0.1, generation = 9)
        assertEquals(ReaderPlaybackAnchor(2, 9), activeReaderAnchor(icu, article, active))
        assertNull(activeReaderAnchor(icu, "different article", active))
        assertNull(activeReaderAnchor(icu, article, active.copy(index = 3)))
        assertNull(activeReaderAnchor(icu, article, active.copy(segmentation = ReaderSegmentation.SAT)))
        val sat = ReadingPlan.create(text, VoiceLanguage.ENGLISH, ReaderSegmentation.SAT)
        assertEquals(ReaderPlaybackAnchor(2, 9), activeReaderAnchor(
            sat, article, active.copy(segmentation = ReaderSegmentation.SAT),
        ))
        assertNull(activeReaderAnchor(null, article, active))
    }

    @Test
    fun savedPositionUsesCanonicalProgressAndClampsTheEndSentinel() {
        assertEquals(1, savedReaderIndex(icu, icu.progress(Position(1, 0.0))))
        assertEquals(2, savedReaderIndex(icu, 1.0))
        assertEquals(0, savedReaderIndex(icu, Double.NaN))
        assertNull(savedReaderIndex(ReadingPlan.create("", VoiceLanguage.ENGLISH), 0.0))
    }

    @Test
    fun manualWindowStaysPutUntilExplicitResumeIncludingTheSameIndex() {
        val following = ReaderFollowState()
        assertEquals(0, following.window(99, 250))
        assertEquals(100, following.window(100, 250))
        val detached = following.detach(100)
        assertEquals(100, detached.window(220, 250))
        assertEquals(detached, detached.refresh())
        assertEquals(0, detached.detach(0).window(220, 250))
        val resumed = detached.resume()
        assertTrue(resumed.following)
        assertEquals(200, resumed.window(220, 250))
        assertNotEquals(resumed.request, resumed.resume().request)
        assertEquals(100, ReaderFollowState(following = false, manualWindow = 900).window(0, 130))
    }

    @Test
    fun newerManualNavigationInvalidatesAnOldSeekCompletion() {
        val intent = ReaderNavigationIntent()
        val seek = intent.next()
        assertTrue(intent.isCurrent(seek))
        val drag = intent.next()
        assertFalse(intent.isCurrent(seek))
        assertTrue(intent.isCurrent(drag))
    }

    @Test
    fun locateActualTextRangeWithinOneParagraphInsteadOfItsStart() {
        val paragraphs = visibleParagraphs(listOf(
            Segment("First sentence.", true),
            Segment("Second 🐱 sentence.", false),
            Segment("Third sentence.", false),
        ), 0)
        val paragraph = paragraphs.single()
        val range = requireNotNull(readerSegmentRange(paragraph, 1))
        val combined = paragraph.joinToString(" ") { it.value.text }
        assertEquals("Second 🐱 sentence.", combined.substring(range.start, range.endExclusive))
        assertEquals(0, readerSegmentRange(paragraph, 0)?.start)
        assertNull(readerSegmentRange(paragraph, 4))
    }

    @Test
    fun onlyScrollWhenActualHighlightedLinesAreOutsideTheSafeViewport() {
        assertEquals(0, readerScrollDelta(240, 280, 220, 600))
        assertEquals(-60, readerScrollDelta(160, 260, 220, 600))
        assertEquals(540, readerScrollDelta(760, 800, 220, 600))
        assertEquals(20, readerScrollDelta(240, 800, 220, 600))
        assertEquals(0, readerScrollDelta(240, 800, 600, 220))
    }
}
