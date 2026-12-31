package org.beuke.localreader

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VoiceEmbeddingTest {
    private fun array(format: String, data: ByteArray, version: Int = 1, shape: String = "1, 256"): ByteArray {
        val header = "{'descr': '$format', 'fortran_order': False, 'shape': ($shape), }\n".toByteArray()
        val prefix = ByteBuffer.allocate(if (version == 1) 10 else 12).order(ByteOrder.LITTLE_ENDIAN)
        prefix.put(0x93.toByte()).put("NUMPY".toByteArray()).put(version.toByte()).put(0)
        if (version == 1) prefix.putShort(header.size.toShort()) else prefix.putInt(header.size)
        return prefix.array() + header + data
    }

    @Test
    fun halfPrecisionPreservesSignAndSubnormalValues() {
        val data = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        data.putShort(0x3c00).putShort(0xc000.toShort()).putShort(1).putShort(0x7bff)
        val embedding = Npy.read(array("<f2", data.array()))
        val expected = floatArrayOf(1f, -2f, Math.scalb(1f, -24), 65504f)
        assertArrayEquals(expected, embedding.row(0).copyOf(4), 0f)
    }

    @Test
    fun bigEndianRowsAreBoundedAndCopied() {
        val data = ByteBuffer.allocate(2048).putFloat(0, 1f).putFloat(1024, -3.5f)
        val embedding = Npy.read(array(">f4", data.array(), version = 2, shape = "2, 256"))
        assertEquals(1f, embedding.row(0).first(), 0f)
        embedding.row(1)[0] = 0f
        assertEquals(-3.5f, embedding.row(100).first(), 0f)
    }

    @Test
    fun rejectsMalformedShapesTruncatedHeadersAndNonFiniteSamples() {
        val data = ByteArray(512)
        val inputs = listOf(
            array("<f2", data, shape = "1, invalid, 256"),
            array("<f2", data, version = 2).copyOf(10),
            array("<f2", data.copyOf(511)),
            array(">f2", ByteBuffer.allocate(512).putShort(0x7c00).array()),
            array(">f4", ByteBuffer.allocate(1024).putFloat(Float.NaN).array()),
        )
        inputs.forEach { assertThrows(IllegalArgumentException::class.java) { Npy.read(it) } }
    }
}
