package org.beuke.localreader

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Streaming PCM writer that finalizes a RIFF WAV header and bounds the output size. */
class WavWriter(
    val file: File,
    private val maxBytes: Long = 0xfffffff0L - 44L,
    resumeBytes: Long = 0,
) : Closeable {
    private val out = RandomAccessFile(file, "rw")
    private var bytes = resumeBytes
    private var closed = false
    private val buf = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)

    init {
        try {
            require(resumeBytes in 0..maxBytes && resumeBytes % 2L == 0L)
            if (resumeBytes == 0L) {
                out.setLength(0)
                out.write(ByteArray(44))
            } else {
                require(out.length() >= 44L + resumeBytes) { "Audio checkpoint is incomplete" }
                out.setLength(44L + resumeBytes)
                out.seek(44L + resumeBytes)
            }
        } catch (e: Exception) {
            out.close()
            throw e
        }
    }

    /** Sync the PCM written so far and return the committed byte offset. */
    fun checkpointBytes(): Long {
        check(!closed)
        out.fd.sync()
        return bytes
    }

    val durationMs
        get() = bytes * 1000 / (48000)

    /**
     * Convert a bounded PCM range to signed 16-bit samples and append it without retaining the
     * whole output.
     */
    fun append(pcm: FloatArray, start: Int = 0, end: Int = pcm.size) {
        check(!closed)
        require(start in 0..end && end <= pcm.size)
        val amount = (end - start) * 2L
        if (bytes + amount > maxBytes) throw IOException("WAV exceeds the file size limit")
        if (file.parentFile?.usableSpace?.let { it < amount + 1024 * 1024 } == true)
            throw IOException("Insufficient storage space")
        buf.clear()
        for (i in start until end) {
            val s = pcm[i].takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
            buf.putShort((s * (if (s < 0) 32768 else 32767)).toInt().toShort())
            if (!buf.hasRemaining()) {
                out.write(buf.array(), 0, buf.position())
                buf.clear()
            }
        }
        if (buf.position() > 0) out.write(buf.array(), 0, buf.position())
        bytes += amount
    }

    /** Finalize the WAV header and close file resources. */
    override fun close() {
        if (closed) return
        closed = true
        try {
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray(Charsets.US_ASCII))
                .putInt((bytes + 36).toInt())
                .put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
                .putInt(16)
                .putShort(1)
                .putShort(1)
                .putInt(24000)
                .putInt(48000)
                .putShort(2)
                .putShort(16)
                .put("data".toByteArray(Charsets.US_ASCII))
                .putInt(bytes.toInt())
            out.seek(0)
            out.write(h.array())
            out.fd.sync()
        } finally {
            out.close()
        }
    }
}
