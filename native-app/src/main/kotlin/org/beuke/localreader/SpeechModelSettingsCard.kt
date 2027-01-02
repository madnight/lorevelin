package org.beuke.localreader

import android.content.Context
import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

/** Both model families are bundled; switching is serialized with the current playback session. */
@UnstableApi
@Composable
internal fun SpeechModelSettingsCard(model: SpeechModel, onChanging: () -> Unit) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val controller by rememberReaderController(context) { error = it }
    OriginalCard(Modifier.testTag("SettingsSpeechModel")) {
        Text("Speech model", style = MaterialTheme.typography.titleMedium)
        Text(
            "Nano is the recommended fast model. Mini uses more memory and may read more slowly. " +
                "Both work offline in all eight languages.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ModelChoices(model, enabled = controller != null && !pending) { option ->
            val active = controller
            if (option != model && active != null) {
                onChanging()
                pending = true
                error = null
                requestSpeechModel(context, active, option) { message ->
                    error = message
                    pending = false
                }
            }
        }
        Text(
            if (pending) "Switching model…" else "Playback pauses. Resume to use the selected model. " +
                "Exports already in progress keep their original model.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelChoices(model: SpeechModel, enabled: Boolean, onChoose: (SpeechModel) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SpeechModel.entries.forEach { option ->
            FilterChip(
                selected = option == model,
                enabled = enabled,
                onClick = { onChoose(option) },
                label = { Text(option.title) },
                modifier = Modifier.testTag("SpeechModel:${option.name}"),
            )
        }
    }
}

/** Do not persist directly: the service checkpoints current playback and commits the selection. */
@UnstableApi
private fun requestSpeechModel(
    context: Context,
    controller: MediaController,
    model: SpeechModel,
    onResult: (String?) -> Unit,
) {
    try {
        val future = controller.sendCustomCommand(
            ReaderCommands.MODEL, Bundle().apply { putString("model", model.name) },
        )
        future.addListener({ onResult(speechModelResponse { future.get() }) }, ContextCompat.getMainExecutor(context))
    } catch (e: IllegalStateException) {
        onResult(e.message ?: "Playback service disconnected. Try again.")
    }
}

/** Keep UI state authoritative only after a successful command result and preference listener. */
private fun speechModelResponse(result: () -> SessionResult): String? = try {
    if (result().resultCode == SessionResult.RESULT_SUCCESS) null else SWITCH_ERROR
} catch (_: CancellationException) {
    "Speech model switch was interrupted."
} catch (_: ExecutionException) {
    SWITCH_ERROR
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    "Speech model switch was interrupted."
}

private const val SWITCH_ERROR = "Could not switch speech model. Try again."
