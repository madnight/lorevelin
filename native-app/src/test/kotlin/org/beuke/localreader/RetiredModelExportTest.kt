package org.beuke.localreader

import org.junit.Assert.assertThrows
import org.junit.Test

class RetiredModelExportTest {
    @Test
    fun rejectsQueuedMiniJobsWithoutAReplacementVoice() {
        assertThrows(IllegalArgumentException::class.java) {
            requireSupportedExport("mini", "mini:de:felix")
        }
        assertThrows(IllegalArgumentException::class.java) {
            requireSupportedExport(null, "mini:en:eleanor")
        }
    }

    @Test
    fun permitsLegacyAndExplicitNanoJobs() {
        requireSupportedExport(null, "auto")
        requireSupportedExport("nano", "nano:de:paul")
    }
}
