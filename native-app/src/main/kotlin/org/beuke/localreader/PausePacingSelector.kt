package org.beuke.localreader

import android.content.SharedPreferences
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Present one bounded global setting without changing currently generated audio. */
@Composable
internal fun PausePacingSelector() {
    val context = LocalContext.current
    var pacing by remember { mutableStateOf(PausePreferences.get(context)) }
    var expanded by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val store = PausePreferences.store(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PausePreferences.KEY) pacing = PausePreferences.get(context)
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    TextButton(onClick = { expanded = true }) { Text("Pauses: ${pacing.label}") }
    if (expanded) {
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text("Speech pauses") },
            text = {
                Column {
                    Text(
                        "Changes silence between phrases and sentences, not speaking speed. " +
                            "Applies when opening or seeking an article and to new exports or speech requests."
                    )
                    for (option in PausePacing.entries) {
                        TextButton(onClick = {
                            PausePreferences.set(context, option)
                            expanded = false
                        }) { Text(option.label + if (option == pacing) " (selected)" else "") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { expanded = false }) { Text("Close") } },
        )
    }
}
