package org.beuke.localreader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

private val unsafeFilenameCharacters = Regex("[^\\p{L}\\p{N} ._-]")

/**
 * Renders the current export state. The activity owns the document picker and all cancellation
 * effects.
 */
@Composable
internal fun ExportStatus(state: ExportState, onCancel: () -> Unit, onSave: (String) -> Unit) {
    when (state) {
        is ExportState.Running -> {
            Text("Converting ${state.title}")
            LinearProgressIndicator(
                progress = { state.completed.toFloat() / state.total.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = onCancel) { Text("Cancel export") }
        }
        is ExportState.Ready ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state.error ?: "Audio ready", Modifier.weight(1f))
                Button(
                    onClick = {
                        onSave(
                            state.title.replace(unsafeFilenameCharacters, "_").take(100) + ".wav"
                        )
                    }
                ) {
                    Text("Save WAV")
                }
                TextButton(onClick = onCancel) { Text("Discard") }
            }
        is ExportState.Failed -> {
            Text(state.message, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onCancel) { Text("Dismiss") }
        }
        is ExportState.Saving -> Text("Saving audio…")
        ExportState.Idle -> Unit
    }
}
