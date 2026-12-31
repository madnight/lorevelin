package org.beuke.localreader

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DiskReadingPlanTest {
    @Test
    fun diskPlanPreservesProgressAndReadsOnlyRequestedSegments() {
        val file = File.createTempFile("disk-plan", ".segments")
        val first = "First."
        val second = "Über sieben Brücken."
        val firstBytes = first.toByteArray(Charsets.UTF_8)
        val secondBytes = second.toByteArray(Charsets.UTF_8)
        file.writeBytes(firstBytes + secondBytes)
        val records = listOf(
            SegmentRecord(0, firstBytes.size, first.length, true),
            SegmentRecord(firstBytes.size.toLong(), secondBytes.size, second.length, true),
        )
        val plan = ReadingPlan.disk(DiskSegments(file, records), records, listOf(PlanChapter("Chapter 2", 1)))
        plan.use {
            assertEquals(first, it.segments[0].text)
            assertEquals(second, it.segments[1].text)
            val progress = it.progress(Position(1, 0.0))
            assertEquals(Position(1, 0.0), it.seek(progress))
            assertEquals(1, it.chapters.single().segment)
        }
        assertFalse(file.exists())
    }
}
