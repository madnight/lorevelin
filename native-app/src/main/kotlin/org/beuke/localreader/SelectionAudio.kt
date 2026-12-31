package org.beuke.localreader

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Transient playback uses the same offline model as the system TTS service, but no library/cache. */
internal class SelectionAudio(private val engine: NanoEngine) {
    /** Speak bounded, sentence-sized selections sequentially without buffering the entire document. */
    suspend fun play(
        text: String, voice: Voice, pacing: PausePacing = PausePacing.NORMAL,
        onSegment: suspend (Int, Int) -> Unit,
    ) =
        engine.withVoiceActivity {
            withContext(Dispatchers.IO) {
                require(text.isNotBlank() && text.length <= MAX_SELECTED_TEXT)
                val plan = ReadingPlan.create(text, voice.language)
                check(plan.segments.isNotEmpty())
                val track = createTrack()
                try {
                    track.play()
                    var written = 0L
                    for ((index, segment) in plan.segments.withIndex()) {
                        ensureActive()
                        onSegment(index + 1, plan.segments.size)
                        engine.synthesizePcm(segment.text, voice, 1f, pacing = pacing) { pcm, start, end ->
                            write(track, pcm, start, end)
                            written += end - start
                        }
                    }
                    check(written > 0) { "Empty synthesized selection" }
                    drain(track, written)
                } finally {
                    // In particular, do not allow queued audio to continue after leaving the screen.
                    try {
                        track.pause()
                        track.flush()
                    } catch (_: IllegalStateException) {
                        // A disconnected device may already have invalidated playback.
                    } finally {
                        track.release()
                    }
                }
            }
        }

    /** Create a small streaming buffer; no native output is written to a file. */
    private fun createTrack(): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        if (minimum <= 0) throw IOException("Audio output unavailable")
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimum, DESIRED_BUFFER_BYTES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IOException("Audio output unavailable")
        }
        return track
    }

    /** Use cancellable nonblocking writes so a full or stalled device cannot trap Stop or Back. */
    private suspend fun write(track: AudioTrack, pcm: FloatArray, start: Int, end: Int) {
        var offset = start
        var lastProgress = SystemClock.elapsedRealtime()
        while (offset < end) {
            currentCoroutineContext().ensureActive()
            val count = track.write(pcm, offset, minOf(WRITE_SAMPLES, end - offset), AudioTrack.WRITE_NON_BLOCKING)
            if (count < 0) throw IOException("Audio output failed")
            if (count > 0) {
                offset += count
                lastProgress = SystemClock.elapsedRealtime()
            } else {
                if (SystemClock.elapsedRealtime() - lastProgress > STALL_LIMIT_MS)
                    throw IOException("Audio output stalled")
                delay(POLL_MS)
            }
        }
    }

    /** Wait only for queued audio, with a finite stall bound and normal coroutine cancellation. */
    private suspend fun drain(track: AudioTrack, written: Long) {
        var lastPosition = -1L
        var lastProgress = SystemClock.elapsedRealtime()
        while (true) {
            val position = track.playbackHeadPosition.toLong() and UNSIGNED_INT_MASK
            if (position >= written) return
            if (position != lastPosition) {
                lastPosition = position
                lastProgress = SystemClock.elapsedRealtime()
            } else if (SystemClock.elapsedRealtime() - lastProgress > STALL_LIMIT_MS) {
                throw IOException("Audio output stalled")
            }
            delay(POLL_MS)
        }
    }

    private companion object {
        const val SAMPLE_RATE = 24_000
        const val DESIRED_BUFFER_BYTES = SAMPLE_RATE * Float.SIZE_BYTES / 4
        const val WRITE_SAMPLES = 4096
        const val POLL_MS = 20L
        const val STALL_LIMIT_MS = 15_000L
        const val UNSIGNED_INT_MASK = 0xffffffffL
    }
}
