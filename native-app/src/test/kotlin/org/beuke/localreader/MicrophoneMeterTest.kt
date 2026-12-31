package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class MicrophoneMeterTest {
    @Test
    fun silenceAndQuietBackgroundStayFlat() {
        val history = mutableListOf<List<Float>>()
        val meter = MicrophoneMeter(history::add)
        meter.accept(FloatArray(ASR_SAMPLE_RATE) { 0.001f })
        assertTrue(history.isNotEmpty())
        assertTrue(history.last().all { it == 0f })
    }

    @Test
    fun actualSignalProducesBoundedLevelsThenReturnsToSilence() {
        val history = mutableListOf<List<Float>>()
        val meter = MicrophoneMeter(history::add)
        meter.accept(FloatArray(ASR_SAMPLE_RATE / 2) { if (it % 2 == 0) 0.2f else -0.2f })
        assertTrue(history.last().last() > 0.3f)
        assertTrue(history.last().all { it in 0f..1f })
        meter.accept(FloatArray(ASR_SAMPLE_RATE * 3))
        assertTrue(history.last().all { it == 0f })
        assertEquals(MicrophoneMeter.HISTORY_SIZE, history.last().size)
    }

    @Test
    fun windowingIsIndependentOfRecorderChunkBoundaries() {
        val a = mutableListOf<List<Float>>()
        val b = mutableListOf<List<Float>>()
        val input = FloatArray(2400) { if (it < 800) 0f else 0.2f }
        MicrophoneMeter(a::add).accept(input)
        val meter = MicrophoneMeter(b::add)
        input.asList().chunked(113).forEach { meter.accept(it.toFloatArray()) }
        assertEquals(a, b)
        assertEquals(3, a.size)
    }

    @Test
    fun nonFiniteInputCannotCorruptLevel() {
        val history = mutableListOf<List<Float>>()
        MicrophoneMeter(history::add).accept(FloatArray(800) { Float.NaN })
        assertEquals(0f, history.last().last(), 0f)
    }
}
