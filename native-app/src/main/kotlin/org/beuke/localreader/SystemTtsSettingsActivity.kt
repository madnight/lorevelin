package org.beuke.localreader

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Android Text-to-speech settings opens this screen to configure default local speakers. */
class SystemTtsSettingsActivity : ComponentActivity() {
    /** Expose the settings without granting access to library items or incoming spoken text. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LorevelinTheme(isSystemInDarkTheme()) {
                Column(Modifier.fillMaxSize().padding(20.dp)) {
                    Text("Lorevelin system voices", style = MaterialTheme.typography.headlineSmall)
                    Text("Choose the default voice for each language. All voices work offline.")
                    LazyColumn(Modifier.weight(1f)) {
                        items(VoiceLanguage.entries) { language -> VoicePreference(language) }
                    }
                    TextButton(onClick = ::finish) { Text("Done") }
                }
            }
        }
    }
}

/** Cycle the default speaker through a visible list without changing individual article voices. */
@Composable
private fun VoicePreference(language: VoiceLanguage) {
    val context = LocalContext.current
    var voice by remember { mutableStateOf(SystemTtsVoices.default(context, language)) }
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text("${language.title}: ${voice.name}")
    }
    if (expanded) {
        language.voices.forEach { name ->
            TextButton(onClick = {
                voice = Voice(language, name)
                SystemTtsVoices.setDefault(context, voice)
                expanded = false
            }) {
                Text(name, color = if (voice.name == name) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
