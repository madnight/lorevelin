package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class LegacyEntryTest {
    @Test
    fun migrationPreservesProgressPrecedenceAndSlots() {
        assertNull(LegacyEntry().articleAt(1))
        val entry = LegacyEntry(text = "one\ntwo", index = 1)
        val article = requireNotNull(entry.articleAt(2))
        assertEquals(0.5, article.progress, 0.0)
        assertEquals("00000000-0000-0000-0000-000000000002", article.id)
        val estimated = entry.copy(progressEstimate = -0.2)
        assertEquals(0.0, requireNotNull(estimated.articleAt(2)).progress, 0.0)
        assertEquals(
            1.0,
            requireNotNull(estimated.copy(complete = true).articleAt(2)).progress,
            0.0,
        )
    }
}
