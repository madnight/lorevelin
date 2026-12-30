package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class PcmWindowTest {
    @Test
    fun firstPartKeepsItsAttackAndLaterPartsSkipPadding() {
        val frames = longArrayOf(3, 4, 3)
        assertEquals(PcmWindow(0, 80), pcmWindow(100, frames, true))
        assertEquals(PcmWindow(20, 80), pcmWindow(100, frames, false))
        assertEquals(PcmWindow(0, 1), pcmWindow(1, longArrayOf(10000), false))
        assertEquals(PcmWindow(0, 10), pcmWindow(10, longArrayOf(0), false))
    }

    @Test
    fun fadeDoesNotTouchPaddingOrTheInterior() {
        val samples = FloatArray(20) { 1f }
        PcmWindow(2, 18).fadeEdges(samples)
        assertArrayEquals(FloatArray(20) { if (it == 2 || it == 17) 0f else 1f }, samples, 0f)
    }

    @Test
    fun invalidDurationsDoNotProduceSampleOffsets() {
        for (frames in listOf(longArrayOf(), longArrayOf(-1), longArrayOf(10001))) {
            assertThrows(IllegalArgumentException::class.java) { pcmWindow(100, frames, false) }
        }
    }
}
