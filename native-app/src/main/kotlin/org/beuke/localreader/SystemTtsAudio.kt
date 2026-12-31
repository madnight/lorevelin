package org.beuke.localreader

import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Bridge the shared model worker to Android's synchronous TTS callback. */
internal class SystemTtsAudio(private val engine: NanoEngine) {
    /**
     * A one-buffer channel bridges native inference and the platform synthesis thread.
     * Backpressure and cancellation bound audio memory without retaining or saving requests.
     */
    suspend fun stream(
        text: String,
        voice: Voice,
        speechRate: Int,
        bufferSize: Int,
        callback: SynthesisCallback,
    ) = coroutineScope {
        val audio = Channel<ByteArray>(1)
        val rate = (speechRate / RATE_PERCENT).coerceIn(MIN_RATE, MAX_RATE)
        launch {
            try {
                for (segment in ReadingPlan.create(text, voice.language).segments) {
                    ensureActive()
                    engine.synthesizePcm(segment.text, voice, rate) { pcm, start, end ->
                        sendPcm(audio, pcm, start, end, bufferSize)
                    }
                }
            } finally {
                audio.close()
            }
        }
        for (bytes in audio) {
            ensureActive()
            if (callback.audioAvailable(bytes, 0, bytes.size) != TextToSpeech.SUCCESS)
                throw CancellationException("Android stopped consuming audio")
        }
    }

    /** Convert each bounded PCM slice to the little-endian signed 16-bit format Android expects. */
    private suspend fun sendPcm(
        audio: Channel<ByteArray>,
        pcm: FloatArray,
        start: Int,
        end: Int,
        bufferSize: Int,
    ) {
        var offset = start
        while (offset < end) {
            val count = minOf(bufferSize / Short.SIZE_BYTES, end - offset)
            val bytes = ByteBuffer.allocate(count * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            repeat(count) { i ->
                val sample = pcm[offset + i].coerceIn(-1f, 1f)
                bytes.putShort((sample * if (sample < 0) PCM_NEGATIVE else PCM_POSITIVE).toInt().toShort())
            }
            audio.send(bytes.array())
            offset += count
        }
    }

    private companion object {
        const val RATE_PERCENT = 100f
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 2f
        const val PCM_NEGATIVE = 32768
        const val PCM_POSITIVE = 32767
    }
}
