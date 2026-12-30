package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class OcrDimensionsTest {
    @Test
    fun ordinaryPagesKeepTheOriginalScale() {
        assertEquals(1000 to 700, ocrDimensions(500, 350))
        assertEquals(2000 to 2000, ocrDimensions(6000, 6000))
    }

    @Test
    fun roundingCannotExceedBitmapBudget() {
        for (w in listOf(1, 2, 1024, 4_000_001, Int.MAX_VALUE)) {
            for (h in listOf(1, 2, 1024, 4_000_001, Int.MAX_VALUE)) {
                val (width, height) = ocrDimensions(w, h)
                assertTrue(width > 0 && height > 0)
                assertTrue(width.toLong() * height <= BookImporter.MAX_PIXELS)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { ocrDimensions(0, 100) }
    }
}
