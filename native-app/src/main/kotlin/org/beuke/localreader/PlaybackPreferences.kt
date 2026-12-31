package org.beuke.localreader

import kotlin.math.roundToLong

internal val playbackSpeeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
internal val sleepTimerOptions = listOf(0, 5, 10, 15, 30, 45, 60, 90, 120)
private const val MILLIS_PER_MINUTE = 60_000L

/** State owned by the playback service, not by any particular reader screen. */
data class PlaybackPreferences(val speed: Float = 1f, val sleepMinutes: Int = 0)

internal fun validPlaybackSpeed(speed: Float) = speed in playbackSpeeds
internal fun validSleepMinutes(minutes: Int) = minutes in sleepTimerOptions

/** Scale a normal-speed estimate without modifying stored text progress or export audio. */
internal fun adjustedListeningSeconds(seconds: Long, speed: Float): Long {
    require(validPlaybackSpeed(speed))
    return (seconds.coerceAtLeast(0) / speed.toDouble()).roundToLong()
}

/** A sleep timer is a monotonic elapsed-realtime deadline; zero denotes disabled. */
internal fun sleepDeadline(now: Long, minutes: Int): Long {
    require(now >= 0 && validSleepMinutes(minutes))
    return if (minutes == 0) 0 else Math.addExact(now, minutes * MILLIS_PER_MINUTE)
}

/** Round up while the timer is active so the UI does not show zero before it expires. */
internal fun sleepMinutesRemaining(deadline: Long, now: Long): Int {
    if (deadline <= now) return 0
    return ((deadline - now + MILLIS_PER_MINUTE - 1) / MILLIS_PER_MINUTE).toInt()
}
