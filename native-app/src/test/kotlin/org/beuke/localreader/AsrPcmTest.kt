package org.beuke.localreader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AsrPcmTest {
    @Test
    fun resamplingPreservesOrderAcrossInputBoundaries() = runBlocking {
        val output = mutableListOf<Float>()
        val resampler = PcmResampler(8_000) { chunk -> output.addAll(chunk.toList()) }
        resampler.accept(floatArrayOf(0f, 0.5f))
        resampler.accept(floatArrayOf(1f, 0.5f))
        resampler.finish()
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f, 1f, 0.75f, 0.5f), output)
    }

    @Test
    fun downsamplingAndChunkBoundAreIndependentOfInputSize() = runBlocking {
        val sizes = mutableListOf<Int>()
        var total = 0
        val resampler = PcmResampler(48_000) { chunk ->
            sizes.add(chunk.size)
            total += chunk.size
            assertTrue(chunk.all { it.isFinite() && it in -1f..1f })
        }
        repeat(30) { resampler.accept(FloatArray(4_800) { 0.2f }) }
        resampler.finish()
        assertEquals(48_000, total)
        assertTrue(sizes.all { it in 1..ASR_INPUT_CHUNK })
    }
}
