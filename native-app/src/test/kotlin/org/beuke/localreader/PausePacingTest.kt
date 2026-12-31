package org.beuke.localreader

import org.junit.Assert.assertEquals
import org.junit.Test

class PausePacingTest {
    @Test
    fun normalPreservesExistingSilence() {
        SpeechPause.entries.forEach { pause ->
            assertEquals(pause.samples, PausePacing.NORMAL.samples(pause.samples))
        }
        assertEquals(3600, PausePacing.NORMAL.samples(3600))
    }

    @Test
    fun shortAndLongScaleEveryBoundary() {
        SpeechPause.entries.forEach { pause ->
            assertEquals(pause.samples / 2, PausePacing.SHORT.samples(pause.samples))
            assertEquals(pause.samples * 3 / 2, PausePacing.LONG.samples(pause.samples))
        }
    }

    @Test
    fun persistedValuesAreBoundedAndUnknownValuesDefaultToNormal() {
        PausePacing.entries.forEach { assertEquals(it, PausePacing.decode(it.name)) }
        assertEquals(PausePacing.NORMAL, PausePacing.decode(null))
        assertEquals(PausePacing.NORMAL, PausePacing.decode("1000000"))
    }
}
