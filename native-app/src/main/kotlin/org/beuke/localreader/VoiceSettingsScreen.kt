package org.beuke.localreader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi

/** Own the screen's transient expansion and persisted voice preferences independently of the library. */
@UnstableApi
@Composable
internal fun VoiceSettingsScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val preview = rememberVoicePreview()
    val previewState by preview.state.collectAsStateWithLifecycle()
    val model by rememberSpeechModel(context)
    var preferred by remember { mutableStateOf(ReaderVoicePreferences.preferredLanguages(context)) }
    var defaults by remember(model) {
        mutableStateOf(VoiceLanguage.entries.associateWith { SystemTtsVoices.default(context, it, model) })
    }
    var expandedTag by rememberSaveable { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding(),
    ) {
        SettingsHeader(onDone)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("SystemVoiceList"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SettingsIntroduction() }
            item { PacingSettingsCard() }
            item { SpeechModelSettingsCard(model) {
                preview.stop()
                expandedTag = null
            } }
            item { ReaderSegmentationCard() }
            item { LanguagesHeading(preferred.size) }
            item { VoiceSampleError(previewState) }
            items(VoiceLanguage.entries, key = { it.tag }) { language ->
                LanguageSettingsCard(
                    voice = defaults.getValue(language),
                    preferred = language in preferred,
                    expanded = expandedTag == language.tag,
                    previewState = previewState,
                    onExpand = {
                        preview.stop()
                        expandedTag = if (expandedTag == language.tag) null else language.tag
                    },
                    onPreferred = { checked ->
                        preferred = if (checked) preferred + language else preferred - language
                        ReaderVoicePreferences.setPreferredLanguages(context, preferred)
                    },
                    onChoose = { voice ->
                        preview.stop()
                        SystemTtsVoices.setDefault(context, voice)
                        defaults = defaults + (language to voice)
                        expandedTag = null
                    },
                    onSample = preview::toggle,
                )
            }
        }
    }
}

/** Keep an unmistakable exit from settings visible even when the language list is scrolled. */
@Composable
private fun SettingsHeader(onDone: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("◉", style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimary)
                }
                Column(Modifier.weight(1f)) {
                    Text("Settings", style = MaterialTheme.typography.titleLarge)
                    Text("Private, offline narration", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = onDone, shape = MaterialTheme.shapes.medium) { Text("Done") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** Explain the scope of the preferences before any controls. */
@Composable
private fun SettingsIntroduction() {
    Text("Voice settings", style = MaterialTheme.typography.headlineSmall)
    Text(
        "Make narration yours. Choose the languages you see and the voices you hear.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Summarize the reader menu filter without implying that any language is disabled. */
@Composable
private fun LanguagesHeading(count: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Languages & voices", style = MaterialTheme.typography.titleMedium)
        Text("$count of ${VoiceLanguage.entries.size} languages in your reader menu",
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            "Default voices apply to new articles and Android text-to-speech. " +
                "Voice choices are saved separately for each model. All languages remain available.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Present common pause lengths directly, without opening a second dialog. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PacingSettingsCard() {
    val context = LocalContext.current
    var pacing by remember { mutableStateOf(PausePreferences.get(context)) }
    OriginalCard(Modifier.testTag("SettingsPacing")) {
        Text("Speech pauses", style = MaterialTheme.typography.titleMedium)
        Text("Adjust the silence between phrases without changing speaking speed.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PausePacing.entries.forEach { option ->
                FilterChip(
                    selected = option == pacing,
                    onClick = {
                        PausePreferences.set(context, option)
                        pacing = option
                    },
                    label = { Text(option.label) },
                    modifier = Modifier.testTag("PausePacing:${option.name}"),
                )
            }
        }
    }
}
