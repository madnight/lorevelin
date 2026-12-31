package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class PlaybackPreferencesTest {
    @Test
    fun speedAdjustsTimeWithoutChangingReadingProgress() {
        assertEquals(300L, adjustedListeningSeconds(600, 2f))
        assertEquals(1200L, adjustedListeningSeconds(600, 0.5f))
        assertEquals(600L, adjustedListeningSeconds(600, 1f))
        assertEquals(0L, adjustedListeningSeconds(0, 1.5f))
    }

    @Test
    fun rejectsInvalidRatesAndTimerValues() {
        assertFalse(validPlaybackSpeed(Float.NaN))
        assertFalse(validPlaybackSpeed(10f))
        assertFalse(validPlaybackSpeed(0f))
        assertTrue(validPlaybackSpeed(1.25f))
        assertFalse(validSleepMinutes(-1))
        assertTrue(validSleepMinutes(0))
        assertTrue(validSleepMinutes(30))
    }

    @Test
    fun timerUsesElapsedRealtimeAndRoundsRemainingUp() {
        val deadline = sleepDeadline(1_000L, 15)
        assertEquals(901_000L, deadline)
        assertEquals(15, sleepMinutesRemaining(deadline, 1_001L))
        assertEquals(1, sleepMinutesRemaining(deadline, 900_999L))
        assertEquals(0, sleepMinutesRemaining(deadline, 901_000L))
        assertEquals(0L, sleepDeadline(1_000L, 0))
    }
}
