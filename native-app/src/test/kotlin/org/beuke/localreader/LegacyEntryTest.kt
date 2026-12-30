package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class LegacyEntryTest {
    @Test fun migrationPreservesProgressPrecedenceAndSlots() {
        val entry = LegacyEntry()
        assertNull(entry.articleAt(1))
        entry.text = "one\ntwo"
        entry.index = 1
        val article = requireNotNull(entry.articleAt(2))
        assertEquals(0.5, article.progress, 0.0)
        assertEquals("00000000-0000-0000-0000-000000000002", article.id)
        entry.progressEstimate = -0.2
        assertEquals(0.0, requireNotNull(entry.articleAt(2)).progress, 0.0)
        entry.complete = true
        assertEquals(1.0, requireNotNull(entry.articleAt(2)).progress, 0.0)
    }
}
