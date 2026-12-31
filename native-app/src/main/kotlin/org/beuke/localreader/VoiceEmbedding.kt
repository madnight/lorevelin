package org.beuke.localreader

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val STYLE_DIMENSION = 256

/** Inference gets its own copy of the style vector, saturating at the last available row. */
internal class VoiceEmbedding(private val rows: Int, private val values: FloatArray) {
    fun row(tokens: Int): FloatArray {
        val start = tokens.coerceAtMost(rows - 1) * STYLE_DIMENSION
        return values.copyOfRange(start, start + STYLE_DIMENSION)
    }
}

/** Decoder for the finite, two-dimensional float16/float32 subset used by bundled speaker packs. */
internal object Npy {
    val FILE_SIZE = 10L..4_000_000L
    private const val MAX_VERSION = 3
    private const val MAX_HEADER_BYTES = 4096
    private const val MAX_ROWS = 4096
    private val magic = "\u0093NUMPY".toByteArray(Charsets.ISO_8859_1)
    private val shape = Regex("""'shape':\s*\(\s*(\d+)\s*,\s*$STYLE_DIMENSION\s*\)""")
    private val format = Regex("""'descr':\s*'([<>]f[24])'""")

    private const val FRACTION_BITS = 10
    private const val FRACTION_SCALE = 1 shl FRACTION_BITS
    private const val EXPONENT_BIAS = 15
    private const val EXPONENT_MASK = 31

    /** Subnormal binary16 values have no implicit leading one and use the minimum exponent. */
    private fun half(bits: Short): Float {
        val exponent = (bits.toInt() ushr FRACTION_BITS) and EXPONENT_MASK
        require(exponent != EXPONENT_MASK) { "Non-finite voice embedding" }
        val fraction = bits.toInt() and (FRACTION_SCALE - 1)
        val significand = if (exponent == 0) fraction else fraction + FRACTION_SCALE
        val value = Math.scalb(significand.toFloat(), maxOf(1, exponent) - EXPONENT_BIAS - FRACTION_BITS)
        return if (bits < 0) -value else value
    }

    private fun readHeader(buffer: ByteBuffer): String {
        require(magic.all { buffer.get() == it }) { "Missing NPY signature" }
        val major = buffer.get().toInt()
        buffer.get() // Minor version
        require(major in 1..MAX_VERSION) { "Unsupported NPY version" }
        require(major == 1 || buffer.remaining() >= Int.SIZE_BYTES) { "Truncated NPY header" }
        val length = if (major == 1) buffer.short.toUShort().toInt() else buffer.int
        require(length in 1..MAX_HEADER_BYTES && length < buffer.remaining()) { "Invalid NPY header size" }
        return ByteArray(length).also { buffer.get(it) }.toString(Charsets.US_ASCII)
    }

    fun read(bytes: ByteArray): VoiceEmbedding {
        require(bytes.size.toLong() in FILE_SIZE)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val header = readHeader(buffer)
        require("'fortran_order': False" in header)
        val rows = requireNotNull(shape.find(header)?.groupValues?.get(1)?.toIntOrNull()) { "Invalid NPY shape" }
        require(rows in 1..MAX_ROWS)
        val dtype = requireNotNull(format.find(header)?.groupValues?.get(1)) { "Unsupported NPY format" }
        buffer.order(if (dtype.startsWith('>')) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        val isHalf = dtype.endsWith('2')
        val count = rows * STYLE_DIMENSION
        require(buffer.remaining() == count * (if (isHalf) Short.SIZE_BYTES else Float.SIZE_BYTES))
        val values = FloatArray(count) { if (isHalf) half(buffer.short) else buffer.float }
        require(values.all(Float::isFinite))
        return VoiceEmbedding(rows, values)
    }
}
