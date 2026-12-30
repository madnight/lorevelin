package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavWriterTest {
    @Test fun headerAndClippingMatchPcm() {
        val file=File.createTempFile("wavtest",".wav")
        try {
            WavWriter(file).use { it.append(floatArrayOf(-2f,0f,2f,Float.NaN));it.append(floatArrayOf(.5f)) }
            val b=file.readBytes()
            assertEquals(54,b.size)
            val bb=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(46,bb.getInt(4));assertEquals(10,bb.getInt(40))
            assertEquals(-32768,bb.getShort(44).toInt())
            assertEquals(32767,bb.getShort(48).toInt())
            assertEquals(0,bb.getShort(50).toInt())
        }finally{file.delete()}
    }
    @Test fun sizeLimitRejectsBeforeAppending() {
        val file=File.createTempFile("wavlimit",".wav")
        try {
            WavWriter(file,4).use { w->
                w.append(floatArrayOf(.5f,0f))
                assertThrows(java.io.IOException::class.java){w.append(floatArrayOf(1f))}
            }
            assertEquals(48,file.length())
        }finally{file.delete()}
    }
}
