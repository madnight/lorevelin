package org.beuke.localreader

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice as AndroidVoice
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking

/** Android's exported, local-only TTS service; never reads or modifies the user's library. */
@UnstableApi
class SystemTtsService : TextToSpeechService() {
    private val active = AtomicReference<Job?>(null)
    @Volatile private var loadedLanguage = VoiceLanguage.ENGLISH

    /** Return the ISO-3 language tuple used by the legacy Android engine API. */
    override fun onGetLanguage(): Array<String> {
        val locale = SystemTtsVoices.locale(loadedLanguage)
        return arrayOf(locale.getISO3Language(), locale.getISO3Country(), "")
    }

    /** Never claim support for languages absent from the bundled models. */
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int =
        SystemTtsVoices.availability(lang, country, variant)

    /** Record a language hint; actual native loading runs lazily on the synthesis worker. */
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        SystemTtsVoices.language(lang)?.let { loadedLanguage = it }
        return onIsLanguageAvailable(lang, country, variant)
    }

    /** List named offline voices through the public Android Voice API. */
    override fun onGetVoices(): List<AndroidVoice> = SystemTtsVoices.all()

    /** Return the configured default for a supported locale. */
    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? =
        SystemTtsVoices.language(lang)?.let { SystemTtsVoices.default(this, it).id }

    /** Reject arbitrary voice identifiers received across the exported service boundary. */
    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (SystemTtsVoices.resolve(voiceName) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    /** Loading is a hint, not an unbounded allocation or download. */
    override fun onLoadVoice(voiceName: String?): Int {
        val voice = SystemTtsVoices.resolve(voiceName) ?: return TextToSpeech.ERROR
        loadedLanguage = voice.language
        return TextToSpeech.SUCCESS
    }

    /** Cancel the active request from Android's stop thread, including waits for the engine lock. */
    override fun onStop() {
        active.get()?.cancel()
    }

    /** Cancel work on service destruction before releasing Android's own synthesis queue. */
    override fun onDestroy() {
        onStop()
        super.onDestroy()
    }

    /** Return one request synchronously; all callback calls stay on Android's synthesis thread. */
    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val job = Job()
        active.set(job)
        try {
            val text = request.charSequenceText?.toString().orEmpty()
            // The chosen voice owns its model for the entire utterance, even if Settings changes.
            val model = SpeechModelPreferences.get(this)
            val voice = SystemTtsVoices.requested(this, request, model)
            if (voice == null || text.isBlank() || text.length > TextToSpeech.getMaxSpeechInputLength()) {
                callback.error(TextToSpeech.ERROR_INVALID_REQUEST)
                return
            }
            val bufferSize = minOf(callback.maxBufferSize, MAX_PCM_BUFFER) and PCM_ALIGNMENT_MASK
            check(bufferSize > 0) { "Invalid platform audio buffer" }
            if (callback.start(PCM_SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS)
                return
            runBlocking(job) {
                SystemTtsAudio(graph.synthesis).stream(
                    text,
                    voice,
                    SystemTtsSettings(
                        speechRate = request.speechRate,
                        speechPitch = request.pitch,
                        pacing = PausePreferences.get(this@SystemTtsService),
                    ),
                    bufferSize,
                    callback,
                )
            }
        } catch (_: CancellationException) {
            // Android dispatches the cancellation to its client. Do not send further audio.
        } catch (_: Exception) {
            // External text is sensitive: never include it or exception messages in logs.
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
        } finally {
            active.compareAndSet(job, null)
            job.cancel()
            callback.done()
        }
    }

    private companion object {
        const val MAX_PCM_BUFFER = 8192
        const val PCM_ALIGNMENT_MASK = -2
    }
}
