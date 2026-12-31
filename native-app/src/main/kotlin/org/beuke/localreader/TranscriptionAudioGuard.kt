package org.beuke.localreader

import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val MEDIA_TIMEOUT_MS = 5000L

/** Checkpoint the reader and release its queued WAVs before audio recognition starts. */
@UnstableApi
internal suspend fun closeReaderForTranscription(context: Context) {
    if (context.graph.playback.value.articleId == null) return
    val token = SessionToken(context, ComponentName(context, ReadingService::class.java))
    val future = MediaController.Builder(context, token).buildAsync()
    try {
        withTimeout(MEDIA_TIMEOUT_MS) {
            val controller = awaitMediaFuture(context, future)
            val result = awaitMediaFuture(context, controller.sendCustomCommand(ReaderCommands.CLOSE, Bundle.EMPTY))
            if (result.resultCode != SessionResult.RESULT_SUCCESS) throw IOException("Could not stop reader")
        }
    } finally { MediaController.releaseFuture(future) }
}

/** Await an Android media future without blocking the main thread. */
private suspend fun <T> awaitMediaFuture(context: Context, future: ListenableFuture<T>): T =
    suspendCancellableCoroutine { continuation ->
        future.addListener({
            if (continuation.isActive) {
                try { continuation.resume(future.get()) }
                catch (e: ExecutionException) { continuation.resumeWithException(e) }
                catch (e: InterruptedException) { continuation.resumeWithException(e) }
                catch (e: java.util.concurrent.CancellationException) { continuation.resumeWithException(e) }
            }
        }, ContextCompat.getMainExecutor(context))
    }

/** Recognition parameters are immutable for the lifetime of a job. */
internal data class TranscriptionOptions(val language: VoiceLanguage?, val recording: Boolean)

/** Reserve exclusive audio focus while recording; its loss cancels the recording. */
internal suspend fun transcribeForeground(
    context: Context,
    options: TranscriptionOptions,
    work: suspend (OfflineAsr) -> Unit,
    emit: suspend (String) -> Unit,
    onReady: () -> Unit,
) {
    val focus = if (options.recording) requestRecordingFocus(context) else null
    try {
        withContext(Dispatchers.IO) {
            OfflineAsr.open(context, options.language).use { asr ->
                withContext(Dispatchers.Main.immediate) { onReady() }
                work(asr)
                asr.finish(emit)
            }
        }
    } finally { focus?.first?.abandonAudioFocusRequest(focus.second) }
}

/** Request transient exclusive focus on behalf of the capture coroutine. */
private suspend fun requestRecordingFocus(context: Context): Pair<AudioManager, AudioFocusRequest> {
    val audio = context.getSystemService(AudioManager::class.java) ?: throw IOException("Audio unavailable")
    val job = currentCoroutineContext()[Job]
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { change -> if (change < 0) job?.cancel() }.build()
    if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        throw IOException("Audio focus unavailable")
    return audio to focus
}
