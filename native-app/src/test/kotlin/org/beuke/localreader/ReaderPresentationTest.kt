package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class ReaderPresentationTest {
    @Test
    fun sentenceWindowsPreserveParagraphsAndOriginalIndices() {
        val segments =
            listOf(Segment("First.", true), Segment("Second.", false), Segment("Next.", true))
        val paragraphs = visibleParagraphs(segments, 0)
        assertEquals(listOf(listOf(0, 1), listOf(2)), paragraphs.map { p -> p.map { it.index } })
        assertEquals(
            listOf(listOf(1), listOf(2)),
            visibleParagraphs(segments, 1).map { p -> p.map { it.index } },
        )
        assertEquals(
            100,
            visibleParagraphs(List(250) { Segment("test", true) }, 100).flatten().size,
        )
        assertTrue(visibleParagraphs(segments, 3).isEmpty())
    }
}
