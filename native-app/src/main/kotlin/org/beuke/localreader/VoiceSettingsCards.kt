package org.beuke.localreader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

/** Show an independent menu switch, current voice and optional choices in one coherent card. */
@Composable
internal fun LanguageSettingsCard(
    voice: Voice,
    preferred: Boolean,
    expanded: Boolean,
    previewState: VoicePreviewState,
    onExpand: () -> Unit,
    onPreferred: (Boolean) -> Unit,
    onChoose: (Voice) -> Unit,
    onSample: (Voice) -> Unit,
) {
    OriginalCard {
        SettingsLanguageTitle(voice.language, voice.model)
        Spacer(Modifier.height(8.dp))
        DefaultVoiceControl(voice, expanded, onExpand)
        if (expanded) {
            VoiceChoices(voice, previewState, onChoose, onSample)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PreferredLanguageControl(voice.language, preferred, onPreferred)
    }
}

/** A language code badge uses the same green accent as the reader's brand. */
@Composable
private fun SettingsLanguageTitle(language: VoiceLanguage, model: SpeechModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Text(language.tag.uppercase(Locale.ROOT), Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f)) {
            Text(language.title, style = MaterialTheme.typography.titleMedium)
            Text("${model.voices(language).size} offline voices", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Label the voice selector and expose its expanded state through its visible button text. */
@Composable
private fun DefaultVoiceControl(voice: Voice, expanded: Boolean, onExpand: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Default voice", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(
            onClick = onExpand,
            modifier = Modifier.testTag("DefaultVoice:${voice.language.tag}"),
            shape = MaterialTheme.shapes.small,
        ) {
            Text("${voice.name} ${if (expanded) "▴" else "▾"}")
        }
    }
}

/** The switch filters the reader menu only; it cannot change the actual voice default. */
@Composable
private fun PreferredLanguageControl(language: VoiceLanguage, preferred: Boolean, onPreferred: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .testTag("PreferredLanguage:${language.tag}")
            .toggleable(value = preferred, role = Role.Switch, onValueChange = onPreferred)
            .semantics { contentDescription = "Show ${language.title} in reader voice menu" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Show in reader menu", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(checked = preferred, onCheckedChange = null)
    }
}

/** Present choices as radio controls while leaving audition a separate action. */
@Composable
private fun VoiceChoices(voice: Voice, state: VoicePreviewState, onChoose: (Voice) -> Unit, onSample: (Voice) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Choose a voice or play a sample.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        voice.model.voices(voice.language).forEach { name ->
            VoiceChoice(Voice(voice.language, name, voice.model), voice.name == name, state, onChoose, onSample)
        }
    }
}

/** Selecting a voice saves it; previewing a sample leaves the selection unchanged. */
@Composable
private fun VoiceChoice(
    voice: Voice,
    selected: Boolean,
    state: VoicePreviewState,
    onChoose: (Voice) -> Unit,
    onSample: (Voice) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(
            if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("VoiceChoice:${voice.id}")
                .selectable(selected = selected, role = Role.RadioButton, onClick = { onChoose(voice) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(8.dp))
            Text(voice.name, style = MaterialTheme.typography.bodyMedium)
        }
        VoiceSampleButton(voice, state, onSample)
    }
}
