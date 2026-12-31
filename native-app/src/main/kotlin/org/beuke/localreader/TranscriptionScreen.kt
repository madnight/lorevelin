package org.beuke.localreader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow

/** Local STT screen with explicit recording, import, cancellation and save actions. */
@Composable
internal fun TranscriptionScreen(
    state: TranscriptionState,
    language: VoiceLanguage?,
    microphoneLevels: StateFlow<List<Float>>,
    onLanguage: (VoiceLanguage?) -> Unit,
    onRecord: () -> Unit,
    onFile: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
    onCopy: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                LorevelinHeader(canAdd = false, onAdd = null, subtitle = "Private, offline transcription")
                ReaderDestinationTabs(transcribing = true, onLibrary = onClose, onTranscribe = {})
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Transcribe audio", style = MaterialTheme.typography.headlineSmall)
            Text("Private and offline. Audio is not saved. " +
                "Transcription is saved only when you choose Save to library.")
            AsrLanguageMenu(language, !state.busy, onLanguage)
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(state.status, modifier = Modifier.testTag("TranscriptionStatus"))
            if (state.recording) MicrophoneWaveform(microphoneLevels)
            if (!state.busy) {
                Button(onClick = onRecord, modifier = Modifier.fillMaxWidth()) { Text("Record speech") }
                OutlinedButton(onClick = onFile, modifier = Modifier.fillMaxWidth()) { Text("Choose audio file") }
            } else {
                if (state.recording) Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop recording")
                }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
            if (state.characters > 0) {
                Text("${state.characters} characters", style = MaterialTheme.typography.labelLarge)
                OutlinedButton(onClick = onCopy, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Copy to clipboard")
                }
                Button(onClick = onSave, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Save to library")
                }
                TextButton(onClick = onClear, enabled = !state.busy) { Text("Clear transcript") }
                if (state.characters > state.preview.length) Text("Showing the latest text only")
                Surface(shape = MaterialTheme.shapes.medium) {
                    Text(state.preview, modifier = Modifier.padding(12.dp).testTag("TranscriptPreview"))
                }
            }
        }
    }
}

/** Let the user opt into auto-detection or select the same supported languages as the reader. */
@Composable
private fun AsrLanguageMenu(language: VoiceLanguage?, enabled: Boolean, onLanguage: (VoiceLanguage?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
            Text(language?.title ?: "Automatic language")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Automatic language") }, onClick = { expanded = false; onLanguage(null) })
            VoiceLanguage.entries.forEach { option ->
                DropdownMenuItem(text = { Text(option.title) }, onClick = { expanded = false; onLanguage(option) })
            }
        }
    }
}
