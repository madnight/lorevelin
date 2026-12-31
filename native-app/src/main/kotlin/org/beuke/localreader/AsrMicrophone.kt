package org.beuke.localreader

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Foreground-only capture; a bounded queue gives inference time without storing source audio. */
internal object AsrMicrophone {
    private const val QUEUE_CHUNKS = 32
    private const val MIC_BUFFER_BYTES = ASR_SAMPLE_RATE * 2
    private const val PCM_MAX = 32768f
    private const val POLL_MS = 15L

    /** Start capture, consume chunks on the calling worker and drain on explicit Stop. */
    suspend fun capture(
        stop: AtomicBoolean,
        onLevels: (List<Float>) -> Unit,
        consume: suspend (FloatArray) -> Unit,
    ) = coroutineScope {
        val queue = Channel<FloatArray>(QUEUE_CHUNKS)
        val producer = launch(Dispatchers.IO) {
            try {
                if (stop.get()) return@launch
                val meter = MicrophoneMeter(onLevels)
                record(stop) { chunk ->
                    meter.accept(chunk)
                    if (queue.trySend(chunk).isFailure) throw IOException("Recognition is too slow to keep up")
                }
            } finally { queue.close() }
        }
        try {
            for (chunk in queue) consume(chunk)
            producer.join()
        } finally {
            stop.set(true)
            producer.cancel()
            queue.cancel()
        }
    }

    /** Permission is checked by the activity; Android still enforces it at actual capture time. */
    @SuppressLint("MissingPermission")
    private suspend fun record(stop: AtomicBoolean, emit: (FloatArray) -> Unit) {
        val record = createRecord()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
            val buffer = ShortArray(ASR_INPUT_CHUNK)
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone did not start" }
            while (!stop.get()) {
                currentCoroutineContext().ensureActive()
                val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                if (count < 0) throw IOException("Microphone read failed")
                if (count > 0) emit(FloatArray(count) { buffer[it] / PCM_MAX }) else delay(POLL_MS)
            }
        } finally {
            try { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() }
            finally { record.release() }
        }
    }
    /** Configure a bounded PCM16 Android recorder. */
    @SuppressLint("MissingPermission")
    private fun createRecord(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(
            ASR_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (min <= 0) throw IOException("Microphone unavailable")
        return AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(ASR_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, MIC_BUFFER_BYTES)).build()
    }

}
