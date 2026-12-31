package org.beuke.localreader

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One segment's PCM16 pitch transform using Media3's existing Sonic processor.
 *
 * Speed stays at 1 so the requested TTS speech rate remains independent of pitch.
 * Android's integer pitch percentage is clamped to 50..200; neutral bypasses DSP entirely.
 * Each input/output buffer is bounded by the platform callback's size and backpressured.
 * Finish at each source range boundary so delayed DSP samples cannot move its marker.
 */
@UnstableApi
internal class SystemTtsPitch(pitchPercent: Int, private val bufferSize: Int) : AutoCloseable {
    init {
        require(bufferSize >= Short.SIZE_BYTES && bufferSize % Short.SIZE_BYTES == 0)
    }

    private val processor = pitchPercent.coerceIn(MIN_PITCH, MAX_PITCH)
        .takeUnless { it == NEUTRAL_PITCH }?.let { pitch ->
            SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(pitch / NEUTRAL_PITCH.toFloat())
                configure(AudioProcessor.AudioFormat(SAMPLE_RATE, 1, C.ENCODING_PCM_16BIT))
                flush()
            }
        }

    /** Consume one little-endian PCM block; never retain an entire utterance. */
    suspend fun accept(bytes: ByteArray, emit: suspend (ByteArray) -> Unit) {
        require(bytes.size <= bufferSize && bytes.size % Short.SIZE_BYTES == 0)
        currentCoroutineContext().ensureActive()
        val sonic = processor
        if (sonic == null) {
            if (bytes.isNotEmpty()) emit(bytes)
            return
        }
        // PCM from the TTS bridge is LE; Sonic interprets its input with the buffer's order.
        sonic.queueInput(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        drain(sonic, emit)
    }

    /** Flush delayed PCM before the next range starts, respecting cancellation and backpressure. */
    suspend fun finish(emit: suspend (ByteArray) -> Unit) {
        currentCoroutineContext().ensureActive()
        val sonic = processor ?: return
        sonic.queueEndOfStream()
        drain(sonic, emit)
        check(sonic.isEnded) { "Pitch processor did not finish" }
    }

    /** Copy output in callback-sized chunks, converting native-endian samples explicitly to LE. */
    private suspend fun drain(sonic: SonicAudioProcessor, emit: suspend (ByteArray) -> Unit) {
        val output = sonic.output.order(ByteOrder.nativeOrder())
        while (output.hasRemaining()) {
            currentCoroutineContext().ensureActive()
            val count = minOf(bufferSize, output.remaining())
            val bytes = ByteArray(count)
            if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) {
                output.get(bytes)
            } else {
                val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                while (le.hasRemaining()) le.putShort(output.short)
            }
            emit(bytes)
        }
    }

    override fun close() {
        processor?.reset()
    }

    private companion object {
        const val SAMPLE_RATE = 24_000
        const val MIN_PITCH = 50
        const val MAX_PITCH = 200
        const val NEUTRAL_PITCH = 100
    }
}
