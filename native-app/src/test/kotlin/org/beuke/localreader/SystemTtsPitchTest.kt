package org.beuke.localreader

import androidx.media3.common.util.UnstableApi
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Objective PCM tests exercise the exact Media3 processor used by the system service. */
@UnstableApi
class SystemTtsPitchTest {
    @Test
    fun neutralPitchIsBitExact() = runBlocking {
        val tone = tone()
        assertArrayEquals(tone, shifted(100, tone))
    }

    @Test
    fun pitchChangesFrequencyWithoutChangingSpeechRate() = runBlocking {
        val tone = tone()
        val higher = shifted(150, tone)
        val lower = shifted(75, tone)
        assertTrue("Higher pitch", abs(frequency(higher) - 330) < 10)
        assertTrue("Lower pitch", abs(frequency(lower) - 165) < 10)
        assertTrue("Higher duration", abs(higher.size - tone.size) < tone.size / 20)
        assertTrue("Lower duration", abs(lower.size - tone.size) < tone.size / 20)
    }

    @Test
    fun extremeRequestsAreClampedAndOutputIsBounded() = runBlocking {
        val tone = tone()
        assertArrayEquals(shifted(50, tone), shifted(Int.MIN_VALUE, tone))
        assertArrayEquals(shifted(200, tone), shifted(Int.MAX_VALUE, tone))
    }

    @Test
    fun cancelledOutputStopsImmediatelyAndNextRangeHasNoLeakedAudio() = runBlocking {
        val tone = tone()
        var outputs = 0
        try {
            SystemTtsPitch(130, BLOCK).use { pitch ->
                for (offset in tone.indices step BLOCK) {
                    pitch.accept(tone.copyOfRange(offset, minOf(tone.size, offset + BLOCK))) {
                        outputs++
                        throw CancellationException("Test consumer stopped")
                    }
                }
                fail("Expected cancellation")
            }
        } catch (_: CancellationException) {
            assertEquals(1, outputs)
        }
        assertArrayEquals(shifted(130, tone), shifted(130, tone))
        val silent = shifted(130, ByteArray(tone.size))
        assertTrue(silent.all { it == 0.toByte() })
    }

    /** Feed callback-sized blocks as the real bridge does, then drain the last delayed samples. */
    private suspend fun shifted(pitch: Int, input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val emit: suspend (ByteArray) -> Unit = {
            assertTrue(it.isNotEmpty() && it.size <= BLOCK && it.size % 2 == 0)
            out.write(it)
        }
        SystemTtsPitch(pitch, BLOCK).use { processor ->
            for (offset in input.indices step BLOCK) {
                processor.accept(input.copyOfRange(offset, minOf(input.size, offset + BLOCK)), emit)
            }
            processor.finish(emit)
        }
        return out.toByteArray()
    }

    private fun tone(): ByteArray {
        val bytes = ByteBuffer.allocate(SAMPLE_RATE * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(SAMPLE_RATE * 2) { i ->
            bytes.putShort((12_000 * sin(2 * PI * 220 * i / SAMPLE_RATE)).toInt().toShort())
        }
        return bytes.array()
    }

    /** Estimate a stationary tone's frequency using positive zero-crossings in its center. */
    private fun frequency(audio: ByteArray): Double {
        val samples = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val start = samples.limit() / 4
        val end = samples.limit() * 3 / 4
        val crossings = (start + 1 until end).count { samples[it - 1] <= 0 && samples[it] > 0 }
        return crossings * SAMPLE_RATE.toDouble() / (end - start)
    }

    private companion object {
        const val SAMPLE_RATE = 24_000
        const val BLOCK = 512
    }
}
