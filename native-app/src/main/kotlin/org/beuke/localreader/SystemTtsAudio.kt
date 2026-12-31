package org.beuke.localreader

import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Immutable settings snapshot from one Android synthesis request. */
internal data class SystemTtsSettings(
    val speechRate: Int,
    val speechPitch: Int = 100,
    val pacing: PausePacing = PausePacing.NORMAL,
)

/** Bridge the shared model worker to Android's synchronous TTS callback. */
@UnstableApi
internal class SystemTtsAudio(private val engine: NanoEngine) {
    private data class AudioChunk(val bytes: ByteArray, val range: TtsRange?)

    /**
     * A one-buffer channel bridges native inference and the platform synthesis thread.
     * Backpressure and cancellation bound audio memory without retaining or saving requests.
     * A segment marker is attached only to its first nonempty PCM buffer.
     */
    suspend fun stream(
        text: String,
        voice: Voice,
        settings: SystemTtsSettings,
        bufferSize: Int,
        callback: SynthesisCallback,
    ) = engine.withVoiceActivity {
        coroutineScope {
            require(bufferSize >= Short.SIZE_BYTES && bufferSize % Short.SIZE_BYTES == 0)
            val audio = Channel<AudioChunk>(1)
            val rate = (settings.speechRate / RATE_PERCENT).coerceIn(MIN_RATE, MAX_RATE)
            launch {
                try {
                    for (range in SystemTtsRanges.create(text, voice.language)) {
                        ensureActive()
                        var marker: TtsRange? = range
                        SystemTtsPitch(settings.speechPitch, bufferSize).use { pitch ->
                            val emit: suspend (ByteArray) -> Unit = { bytes ->
                                audio.send(AudioChunk(bytes, marker))
                                marker = null
                            }
                            engine.synthesizePcm(
                                range.text, voice, rate, SynthesisPriority.SYSTEM_TTS, pacing = settings.pacing,
                            ) { pcm, start, end ->
                                if (start < end) sendPcm(pitch, pcm, start until end, bufferSize, emit)
                            }
                            pitch.finish(emit)
                        }
                    }
                } finally {
                    audio.close()
                }
            }
            var frames = 0
            for (chunk in audio) {
                ensureActive()
                // The marker is relative to the utterance, not to the current native model call.
                chunk.range?.let { callback.rangeStart(frames, it.start, it.end) }
                ensureActive()
                if (callback.audioAvailable(chunk.bytes, 0, chunk.bytes.size) != TextToSpeech.SUCCESS)
                    throw CancellationException("Android stopped consuming audio")
                frames = Math.addExact(frames, chunk.bytes.size / Short.SIZE_BYTES)
            }
        }
    }

    /** Convert each bounded PCM slice to the little-endian signed 16-bit format Android expects. */
    private suspend fun sendPcm(
        pitch: SystemTtsPitch,
        pcm: FloatArray,
        bounds: IntRange,
        bufferSize: Int,
        emit: suspend (ByteArray) -> Unit,
    ) {
        val start = bounds.first
        val end = bounds.last + 1
        var offset = start
        while (offset < end) {
            val count = minOf(bufferSize / Short.SIZE_BYTES, end - offset)
            val bytes = ByteBuffer.allocate(count * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            repeat(count) { i ->
                val sample = pcm[offset + i].coerceIn(-1f, 1f)
                bytes.putShort((sample * if (sample < 0) PCM_NEGATIVE else PCM_POSITIVE).toInt().toShort())
            }
            pitch.accept(bytes.array(), emit)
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
