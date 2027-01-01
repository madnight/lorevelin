package org.beuke.localreader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Foreground transcription. Audio is never stored, and transcript storage requires an explicit Save. */
@UnstableApi
class TranscriptionActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val text = StringBuilder()
    private val microphoneLevels = MutableStateFlow(MicrophoneMeter.emptyHistory())
    private var state by mutableStateOf(TranscriptionState())
    private var language by mutableStateOf<VoiceLanguage?>(null)
    private var job: Job? = null
    private var micStop: AtomicBoolean? = null

    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) startMicrophone()
        else state = state.copy(status = "Microphone permission denied. You can still import audio.")
    }
    private val audioPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) start(false, null) { asr ->
            AsrAudioFile.decode(this, uri) { asr.accept(it, ::append) }
        }
    }

    /** The system microphone permission prompt is invoked only from the Record action. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LorevelinTheme(isSystemInDarkTheme()) {
                TranscriptionScreen(
                    state, language, microphoneLevels, onLanguage = { language = it },
                    onRecord = ::requestMicrophone, onFile = { audioPicker.launch(arrayOf("audio/*")) },
                    onStop = ::stopMicrophone, onCancel = { job?.cancel() },
                    onSave = ::saveTranscript, onClear = ::clearTranscript, onClose = { finish() },
                    onCopy = {
                        if (!state.busy && text.isNotBlank()) {
                            state = state.copy(status = copyTranscriptStatus(this, text.toString()))
                        }
                    },
                )
            }
        }
    }

    /** Stop capturing on backgrounding, including screen-off and activity replacement. */
    override fun onStop() {
        job?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun requestMicrophone() {
        if (state.busy) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED)
            startMicrophone()
        else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    /** Stop capture and let the bounded queued audio finish decoding. */
    private fun stopMicrophone() {
        micStop?.set(true)
        state = state.copy(recording = false, status = "Finishing transcription…")
    }

    private fun startMicrophone() {
        val stop = AtomicBoolean(false)
        start(true, stop) { asr ->
            AsrMicrophone.capture(stop, { microphoneLevels.value = it }) { asr.accept(it, ::append) }
        }
    }

    /** Admit only one job; close the player before loading any additional native model. */
    private fun start(recording: Boolean, stop: AtomicBoolean?, work: suspend (OfflineAsr) -> Unit) {
        if (job?.isCompleted == false || !graph.beginTranscription()) return
        if (graph.imports.state.value is ImportState.Running || graph.export.state.value is ExportState.Running ||
            graph.export.state.value is ExportState.Saving) {
            graph.endTranscription()
            state = state.copy(status = "Finish the current import or export first.")
            return
        }
        val selected = language
        micStop = stop
        text.clear()
        microphoneLevels.value = MicrophoneMeter.emptyHistory()
        state = TranscriptionState(busy = true, recording = recording, status = "Preparing offline recognition…")
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                closeReaderForTranscription(this@TranscriptionActivity)
                graph.synthesis.releaseSentenceForRecognition()
                transcribeForeground(
                    this@TranscriptionActivity, TranscriptionOptions(selected, recording), work, ::append,
                ) {
                    state = state.copy(status = if (recording) "Listening…" else "Transcribing audio…")
                }
                state = state.copy(status = if (text.isEmpty()) "No speech detected" else "Transcription complete")
            } catch (e: CancellationException) {
                state = state.copy(status = "Stopped. Recognized text is kept until you close this screen.")
                throw e
            } catch (_: LinkageError) {
                state = state.copy(status = "Offline recognition engine could not load.")
            } catch (_: Exception) {
                // Do not log exceptions that might contain private URI or transcript text.
                state = state.copy(status = "Transcription stopped. Check audio format, free memory and permissions.")
            } finally {
                micStop = null
                microphoneLevels.value = MicrophoneMeter.emptyHistory()
                state = state.copy(busy = false, recording = false)
                graph.endTranscription()
            }
        }
    }

    /** Append finalized recognized text; only a bounded tail is displayed by Compose. */
    private suspend fun append(value: String) = withContext(Dispatchers.Main.immediate) {
        val extra = if (text.isEmpty()) value else "\n$value"
        require(text.length + extra.length <= ReadingPlan.MAX_TEXT) { "Transcript exceeds library limit" }
        text.append(extra)
        state = state.copy(characters = text.length, preview = text.takeLast(PREVIEW_CHARS).toString())
    }

    private fun clearTranscript() {
        if (state.busy) return
        text.clear()
        state = TranscriptionState()
    }

    /** Reuse the reader's existing atomic local import path. Nothing is saved automatically. */
    private fun saveTranscript() {
        if (state.busy || text.isBlank() || graph.imports.state.value is ImportState.Running) return
        val value = text.toString()
        graph.imports.text(ImportedArticle("Transcription", value, language ?: VoiceLanguage.detect(value)))
        finish()
    }

    private companion object {
        const val PREVIEW_CHARS = 4000
    }
}
