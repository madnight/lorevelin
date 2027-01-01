package org.beuke.localreader

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.dp

/** Android Text-to-speech settings opens this screen to configure default local speakers. */
class SystemTtsSettingsActivity : ComponentActivity() {
    /** Expose the settings without granting access to library items or incoming spoken text. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LorevelinTheme(isSystemInDarkTheme()) {
                val preview = rememberVoicePreview()
                val previewState by preview.state.collectAsStateWithLifecycle()
                var preferred by remember {
                    mutableStateOf(ReaderVoicePreferences.preferredLanguages(this@SystemTtsSettingsActivity))
                }
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp)) {
                    Text("Voice settings", style = MaterialTheme.typography.headlineSmall)
                    Text("Choose default voices for new articles and Android system text-to-speech. " +
                        "Existing articles keep their voices.")
                    Text("Check the languages you want in the reader voice menu. All languages remain available.")
                    PausePacingSelector()
                    VoiceSampleError(previewState)
                    LazyColumn(Modifier.weight(1f).testTag("SystemVoiceList")) {
                        items(VoiceLanguage.entries) { language ->
                            VoicePreference(language, preview, previewState, language in preferred) { checked ->
                                preferred = if (checked) preferred + language else preferred - language
                                ReaderVoicePreferences.setPreferredLanguages(this@SystemTtsSettingsActivity, preferred)
                            }
                        }
                    }
                    TextButton(onClick = ::finish) { Text("Done") }
                }
            }
        }
    }
}

/** Cycle the default speaker through a visible list without changing individual article voices. */
@Composable
private fun VoicePreference(
    language: VoiceLanguage,
    preview: VoicePreviewController,
    state: VoicePreviewState,
    preferred: Boolean,
    onPreferred: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var voice by remember { mutableStateOf(SystemTtsVoices.default(context, language)) }
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = {
            preview.stop()
            expanded = !expanded
        }, modifier = Modifier.weight(1f)) {
            Text("${language.title}: ${voice.name}")
        }
        Checkbox(
            checked = preferred,
            onCheckedChange = onPreferred,
            modifier = Modifier.testTag("PreferredLanguage:${language.tag}").semantics {
                contentDescription = "Show ${language.title} in reader voice menu"
            },
        )
    }
    if (expanded) {
        language.voices.forEach { name ->
            val candidate = Voice(language, name)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    preview.stop()
                    voice = candidate
                    SystemTtsVoices.setDefault(context, voice)
                    expanded = false
                }, modifier = Modifier.weight(1f)) {
                    Text(name, color = if (voice.name == name) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface)
                }
                VoiceSampleButton(candidate, state, preview::toggle)
            }
        }
    }
}
