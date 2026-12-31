package org.beuke.localreader

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.os.Build
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Decode a local SAF audio URI incrementally with Android codecs; no full audio-file allocation. */
internal object AsrAudioFile {
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val STALL_MS = 15_000L
    private const val MAX_PCM_BYTES = 2 * 1024 * 1024
    private const val MAX_CHANNELS = 8
    private const val PCM_MAX = 32768f

    /** Read a user-selected content URI. No URL or network data source is accepted. */
    suspend fun decode(context: Context, uri: Uri, consume: suspend (FloatArray) -> Unit) {
        require(uri.scheme == "content") { "Select a local audio file" }
        decodeSource({ it.setDataSource(context, uri, null) }, consume)
    }

    /** Local fixture entry point: use the same decoder, stream and resampler as the SAF path. */
    internal suspend fun decodeFixture(file: File, consume: suspend (FloatArray) -> Unit) {
        require(file.isFile)
        decodeSource({ it.setDataSource(file.absolutePath) }, consume)
    }

    /** Read the first audio track, downmix and stream 16 kHz PCM. */
    private suspend fun decodeSource(open: (MediaExtractor) -> Unit, consume: suspend (FloatArray) -> Unit) =
        withContext(Dispatchers.IO) {
            val extractor = MediaExtractor()
            try {
                open(extractor)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: throw IOException("No supported audio track")
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("Audio format unknown")
                extractor.selectTrack(track)
                val pcm = PcmSink(consume)
                if (mime == "audio/raw") decodeRaw(extractor, format, pcm)
                else decodeCompressed(extractor, format, mime, pcm)
                pcm.finish()
            } finally { extractor.release() }
        }

    /** WAV/PCM files are already decoded by the extractor. */
    private suspend fun decodeRaw(extractor: MediaExtractor, format: MediaFormat, pcm: PcmSink) {
        pcm.format(format)
        val buffer = ByteBuffer.allocateDirect(MAX_PCM_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var hasNext = true
        while (hasNext) {
            currentCoroutineContext().ensureActive()
            buffer.clear()
            checkPacketSize(extractor, buffer.capacity())
            val count = extractor.readSampleData(buffer, 0)
            if (count < 0) break
            require(count <= buffer.capacity()) { "Audio packet is too large" }
            buffer.position(0).limit(count)
            pcm.write(buffer)
            hasNext = extractor.advance()
        }
    }

    /** Native codec owns only a small bounded set of buffers. Drain each output immediately. */
    private suspend fun decodeCompressed(extractor: MediaExtractor, format: MediaFormat, mime: String, pcm: PcmSink) {
        val codec = MediaCodec.createDecoderByType(mime)
        var started = false
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            started = true
            drainCodec(extractor, codec, pcm)
        } finally {
            try { if (started) codec.stop() } finally { codec.release() }
        }
    }

    /** Alternate between supplying compressed samples and consuming decoded output; detect stalls. */
    private suspend fun drainCodec(extractor: MediaExtractor, codec: MediaCodec, pcm: PcmSink) {
        val info = MediaCodec.BufferInfo()
        var inputEnded = false
        var outputEnded = false
        var lastProgress = SystemClock.elapsedRealtime()
        while (!outputEnded) {
            currentCoroutineContext().ensureActive()
            if (!inputEnded) {
                val index = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (index >= 0) {
                    inputEnded = queueInput(extractor, codec, index)
                    lastProgress = SystemClock.elapsedRealtime()
                }
            }
            val index = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    pcm.format(codec.outputFormat)
                    lastProgress = SystemClock.elapsedRealtime()
                }
                index >= 0 -> {
                    outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    writeOutput(codec, index, info, pcm)
                    lastProgress = SystemClock.elapsedRealtime()
                }
                SystemClock.elapsedRealtime() - lastProgress > STALL_MS -> throw IOException("Audio decoder stalled")
            }
        }
    }

    private fun queueInput(extractor: MediaExtractor, codec: MediaCodec, index: Int): Boolean {
        val buffer = codec.getInputBuffer(index) ?: throw IOException("Audio decoder unavailable")
        buffer.clear()
        checkPacketSize(extractor, buffer.capacity())
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        require(size <= buffer.capacity()) { "Audio packet is too large" }
        codec.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
        extractor.advance()
        return false
    }

    /** Newer Android versions expose the packet size before reading into a bounded buffer. */
    private fun checkPacketSize(extractor: MediaExtractor, capacity: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            require(extractor.sampleSize <= capacity) { "Audio packet is too large" }
    }

    /** Decode buffer ranges must be validated before reading; always release the codec buffer. */
    private suspend fun writeOutput(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo, pcm: PcmSink) {
        try {
            if (info.size > 0) {
                val buffer = codec.getOutputBuffer(index) ?: throw IOException("Audio decoder unavailable")
                require(info.offset >= 0 && info.size in 1..MAX_PCM_BYTES &&
                    info.offset <= buffer.capacity() - info.size)
                buffer.position(info.offset).limit(info.offset + info.size)
                pcm.write(buffer.slice().order(ByteOrder.LITTLE_ENDIAN))
            }
        } finally { codec.releaseOutputBuffer(index, false) }
    }

    /** Decode normalized mono frames, retaining resampling state between output buffers. */
    private class PcmSink(private val consume: suspend (FloatArray) -> Unit) {
        private var channels = 0
        private var rate = 0
        private var encoding = 0
        private var resampler: PcmResampler? = null

        suspend fun format(format: MediaFormat) {
            val nextRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val nextChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val nextEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            require(nextChannels in 1..MAX_CHANNELS &&
                nextEncoding in setOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT)) {
                "Unsupported decoded PCM format"
            }
            if (resampler != null && rate != nextRate) resampler?.finish()
            if (resampler == null || rate != nextRate) resampler = PcmResampler(nextRate, consume)
            channels = nextChannels
            encoding = nextEncoding
            rate = nextRate
        }

        suspend fun write(buffer: ByteBuffer) {
            val sink = resampler ?: throw IOException("Audio decoder format missing")
            val floatPcm = encoding == AudioFormat.ENCODING_PCM_FLOAT
            val frameBytes = channels * if (floatPcm) Float.SIZE_BYTES else Short.SIZE_BYTES
            require(buffer.remaining() % frameBytes == 0) { "Incomplete PCM frame" }
            while (buffer.remaining() >= frameBytes) {
                currentCoroutineContext().ensureActive()
                val frames = minOf(ASR_INPUT_CHUNK, buffer.remaining() / frameBytes)
                val mono = FloatArray(frames) {
                    var sum = 0f
                    repeat(channels) { sum += if (floatPcm) buffer.float else buffer.short / PCM_MAX }
                    sum / channels
                }
                sink.accept(mono)
            }
        }

        suspend fun finish() { resampler?.finish() }
    }
}
