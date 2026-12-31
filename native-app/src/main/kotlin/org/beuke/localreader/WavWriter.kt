package org.beuke.localreader

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val WAV_HEADER_BYTES = 44
private const val MAX_WAV_BYTES = 0xfffffff0L
private const val RIFF_SIZE_OVERHEAD = WAV_HEADER_BYTES - 2 * Int.SIZE_BYTES
private const val PCM_FORMAT_BYTES = 16
private const val FREE_SPACE_RESERVE = 1024 * 1024

/** Streaming PCM writer that finalizes a RIFF WAV header and bounds the output size. */
class WavWriter(
    val file: File,
    private val maxBytes: Long = MAX_WAV_BYTES - WAV_HEADER_BYTES,
    resumeBytes: Long = 0,
) : Closeable {
    private val out: RandomAccessFile
    private var bytes = resumeBytes
    private var closed = false
    private val buf = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)

    init {
        require(maxBytes in 0..MAX_WAV_BYTES - WAV_HEADER_BYTES)
        require(resumeBytes in 0..maxBytes && resumeBytes % Short.SIZE_BYTES == 0L)
        out = RandomAccessFile(file, "rw")
        var initialized = false
        try {
            if (resumeBytes == 0L) {
                out.setLength(0)
                out.write(ByteArray(WAV_HEADER_BYTES))
            } else {
                val checkpoint = WAV_HEADER_BYTES + resumeBytes
                require(out.length() >= checkpoint) { "Audio checkpoint is incomplete" }
                out.setLength(checkpoint)
                out.seek(checkpoint)
            }
            initialized = true
        } finally {
            if (!initialized) out.close()
        }
    }

    /** Sync the PCM written so far and return the committed byte offset. */
    fun checkpointBytes(): Long {
        check(!closed)
        out.fd.sync()
        return bytes
    }

    val durationMs
        get() = bytes * 1000 / PCM_BYTES_PER_SECOND

    /**
     * Convert a bounded PCM range to signed 16-bit samples and append it without retaining the
     * whole output.
     */
    fun append(pcm: FloatArray, start: Int = 0, end: Int = pcm.size) {
        check(!closed)
        require(start in 0..end && end <= pcm.size)
        val amount = (end - start).toLong() * Short.SIZE_BYTES
        if (bytes + amount > maxBytes) throw IOException("WAV exceeds the file size limit")
        if (file.parentFile?.usableSpace?.let { it < amount + FREE_SPACE_RESERVE } == true)
            throw IOException("Insufficient storage space")
        buf.clear()
        for (i in start until end) {
            val sample = pcm[i].takeIf(Float::isFinite) ?: 0f
            buf.putShort(sample.toPcm16())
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
            val h = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray(Charsets.US_ASCII))
                .putInt((bytes + RIFF_SIZE_OVERHEAD).toInt())
                .put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
                .putInt(PCM_FORMAT_BYTES)
                .putShort(1)
                .putShort(1)
                .putInt(PCM_SAMPLE_RATE)
                .putInt(PCM_BYTES_PER_SECOND)
                .putShort(Short.SIZE_BYTES.toShort())
                .putShort(Short.SIZE_BITS.toShort())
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
