package org.beuke.localreader

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Share the native narrator and bounded transient audio path; never write a sample to the library. */
internal class VoicePreviewAudio(private val app: LorevelinApp) {
    private val serial = Mutex()

    /** Acquire short-lived audio focus only when existing reading, export and capture are idle. */
    suspend fun play(voice: Voice) = serial.withLock {
        if (busy()) throw PreviewUnavailableException("Pause reading or finish the current task first.")
        val manager = app.getSystemService(AudioManager::class.java)
            ?: throw PreviewUnavailableException("Audio output unavailable.")
        val owner = currentCoroutineContext()[Job]
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { change -> if (change < 0) owner?.cancel() }
            .build()
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            throw PreviewUnavailableException("Audio focus unavailable.")
        try {
            if (busy()) throw PreviewUnavailableException("Pause reading or finish the current task first.")
            playWhileIdle(voice)
        } finally {
            manager.abandonAudioFocusRequest(focus)
        }
    }

    /** Stop promptly if a media button, export or microphone starts while auditioning. */
    private suspend fun playWhileIdle(voice: Voice) = coroutineScope {
        val owner = currentCoroutineContext()[Job]
        val watcher = launch {
            while (isActive) {
                if (busy()) owner?.cancel()
                delay(BUSY_POLL_MS)
            }
        }
        try {
            SelectionAudio(app.synthesis).play(
                voiceSample(voice.language), voice, PausePreferences.get(app),
            ) { _, _ -> }
        } finally {
            watcher.cancel()
        }
    }

    private fun busy(): Boolean {
        val playback = app.playback.value
        val export = app.export.state.value
        return playback.playing || playback.loading || app.isTranscribing ||
            export is ExportState.Running || export is ExportState.Saving
    }

    private companion object { const val BUSY_POLL_MS = 50L }
}
