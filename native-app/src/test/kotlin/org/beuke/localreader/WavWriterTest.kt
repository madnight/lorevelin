package org.beuke.localreader

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class WavWriterTest {
    @Test
    fun headerAndClippingMatchPcm() {
        val file = File.createTempFile("wavtest", ".wav")
        try {
            WavWriter(file).use {
                it.append(floatArrayOf(-2f, 0f, 2f, Float.NaN))
                it.append(floatArrayOf(.5f))
            }
            val b = file.readBytes()
            assertEquals(54, b.size)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(46, bb.getInt(4))
            assertEquals(24_000, bb.getInt(24))
            assertEquals(48_000, bb.getInt(28))
            assertEquals(2, bb.getShort(32).toInt())
            assertEquals(16, bb.getShort(34).toInt())
            assertEquals(10, bb.getInt(40))
            assertEquals(-32768, bb.getShort(44).toInt())
            assertEquals(32767, bb.getShort(48).toInt())
            assertEquals(0, bb.getShort(50).toInt())
        } finally {
            file.delete()
        }
    }

    @Test
    fun invalidResumeOffsetsDoNotTruncateTheFile() {
        val file = File.createTempFile("wavinvalid", ".wav")
        try {
            WavWriter(file).use { it.append(floatArrayOf(.5f, -.5f)) }
            val original = file.readBytes()
            for (offset in listOf(-2L, 1L, 6L, Long.MAX_VALUE - 1)) {
                assertThrows(IllegalArgumentException::class.java) {
                    WavWriter(file, resumeBytes = offset).close()
                }
                assertArrayEquals(original, file.readBytes())
            }
            assertThrows(IllegalArgumentException::class.java) {
                WavWriter(file, maxBytes = Long.MAX_VALUE).close()
            }
            assertArrayEquals(original, file.readBytes())
        } finally {
            file.delete()
        }
    }

    @Test
    fun sizeLimitRejectsBeforeAppending() {
        val file = File.createTempFile("wavlimit", ".wav")
        try {
            WavWriter(file, 4).use { w ->
                w.append(floatArrayOf(.5f, 0f))
                assertThrows(java.io.IOException::class.java) { w.append(floatArrayOf(1f)) }
            }
            assertEquals(48, file.length())
        } finally {
            file.delete()
        }
    }

    @Test
    fun resumeTruncatesUncommittedPcmTail() {
        val file = File.createTempFile("wavcheckpoint", ".wav")
        try {
            val committed =
                WavWriter(file).use { w ->
                    w.append(floatArrayOf(.1f, .2f))
                    val offset = w.checkpointBytes()
                    w.append(floatArrayOf(.9f, .9f, .9f))
                    offset
                }
            WavWriter(file, resumeBytes = committed).use { w -> w.append(floatArrayOf(.3f)) }
            val bb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(6, bb.getInt(40))
            assertEquals((.3f * 32767).toInt(), bb.getShort(48).toInt())
        } finally {
            file.delete()
        }
    }
}
