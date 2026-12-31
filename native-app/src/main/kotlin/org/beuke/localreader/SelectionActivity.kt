package org.beuke.localreader

import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.io.IOException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Android's selected-text action; speech and selected text never enter the persistent library. */
@UnstableApi
class SelectionActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playbackJob: Job? = null
    private var selectedText: String? = null
    private var language: VoiceLanguage? = null
    private var readOnResume = false
    private var reading by mutableStateOf(false)
    private var status by mutableStateOf("Ready to read")

    /** Accept only the explicit PROCESS_TEXT action, including literal text that resembles a URL. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = if (intent?.action == Intent.ACTION_PROCESS_TEXT) parseIncomingContent(this, intent) else null
        when (content) {
            is IncomingContent.Text -> {
                selectedText = content.value
                language = VoiceLanguage.detect(content.value)
                readOnResume = savedInstanceState == null
            }
            is IncomingContent.Rejected -> status = content.message
            else -> status = "No selected text was provided."
        }
        // Do not keep sensitive text in our Activity's Intent, Bundle or a saved-state registry.
        setIntent(Intent())
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            LorevelinTheme(dark) {
                BackHandler { finish() }
                Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
                    Column(
                        Modifier.fillMaxSize().padding(padding).padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Read selected text", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(8.dp))
                        Text("Lorevelin · Offline · Not saved to your library")
                        language?.let { Text(it.title, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Spacer(Modifier.height(24.dp))
                        Text(status)
                        Spacer(Modifier.height(24.dp))
                        Button(
                            enabled = selectedText != null,
                            onClick = { if (reading) stopReading() else startReading() },
                        ) {
                            Text(if (reading) "Stop" else "Read aloud")
                        }
                        TextButton(onClick = { finish() }) { Text("Close") }
                    }
                }
            }
        }
    }

    /** Audio focus on current Android versions must be requested by the foreground activity. */
    override fun onResume() {
        super.onResume()
        if (readOnResume) {
            readOnResume = false
            startReading()
        }
    }

    /** A selection is ephemeral foreground speech; backgrounding the activity always stops it. */
    override fun onStop() {
        stopReading()
        super.onStop()
    }

    override fun onDestroy() {
        selectedText = null
        scope.cancel()
        super.onDestroy()
    }

    /** Start one local speech operation, without reopening or modifying the prior article. */
    private fun startReading() {
        val text = selectedText
        val selectedLanguage = language
        if (text == null || selectedLanguage == null || playbackJob?.isCompleted == false) return
        reading = true
        status = "Preparing offline audio…"
        playbackJob = scope.launch {
            try {
                pauseReader()
                playSelection(text, selectedLanguage)
                if (isAlive()) status = "Finished"
            } catch (e: CancellationException) {
                if (isAlive()) status = "Stopped"
                throw e
            } catch (_: Exception) {
                // External selection text must not appear in logs or exception diagnostics.
                if (isAlive()) status = "Could not read the selection. Tap Read aloud to retry."
            } finally {
                if (isAlive()) reading = false
            }
        }
    }

    /** Cancel promptly; the streaming writer releases its own AudioTrack in a finally block. */
    private fun stopReading() {
        if (playbackJob?.isCompleted == false) playbackJob?.cancel()
    }

    private fun isAlive() = !isFinishing && !isDestroyed

    /** Pause the existing media session, allowing its normal pause checkpoint to retain position. */
    private suspend fun pauseReader() {
        if (graph.playback.value.articleId == null) return
        val future = MediaController.Builder(
            this,
            SessionToken(this, ComponentName(this, ReadingService::class.java)),
        ).buildAsync()
        try {
            val controller = withTimeoutOrNull(MEDIA_TIMEOUT_MS) {
                suspendCancellableCoroutine<MediaController> { continuation ->
                    future.addListener({
                        if (continuation.isActive) {
                            try {
                                continuation.resume(future.get())
                            } catch (e: ExecutionException) {
                                continuation.resumeWithException(e)
                            } catch (e: java.util.concurrent.CancellationException) {
                                continuation.resumeWithException(e)
                            } catch (e: InterruptedException) {
                                continuation.resumeWithException(e)
                            }
                        }
                    }, ContextCompat.getMainExecutor(this@SelectionActivity))
                }
            } ?: throw IOException("Could not connect to reader")
            controller.pause()
            withTimeoutOrNull(MEDIA_TIMEOUT_MS) {
                while (controller.playWhenReady || graph.playback.value.playing) delay(MEDIA_POLL_MS)
            } ?: throw IOException("Could not pause reader")
        } finally {
            MediaController.releaseFuture(future)
        }
    }

    /** Use the bundled synthesis worker directly, avoiding any fallback to a remote TTS engine. */
    private suspend fun playSelection(text: String, selectedLanguage: VoiceLanguage) {
        val audio = getSystemService(AudioManager::class.java) ?: throw IOException("Audio unavailable")
        val currentJob = currentCoroutineContext()[Job]
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                if (change < 0) currentJob?.cancel()
            }
            .build()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            throw IOException("Audio focus unavailable")
        try {
            val voice = SystemTtsVoices.default(this, selectedLanguage)
            val pacing = PausePreferences.get(this)
            SelectionAudio(graph.synthesis).play(text, voice, pacing) { index, total ->
                withContext(Dispatchers.Main.immediate) {
                    if (isAlive()) status = "Reading selection $index / $total"
                }
            }
        } finally {
            audio.abandonAudioFocusRequest(focus)
        }
    }

    private companion object {
        const val MEDIA_TIMEOUT_MS = 5000L
        const val MEDIA_POLL_MS = 50L
    }
}
