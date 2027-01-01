package org.beuke.localreader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val wikipediaSearchClient by lazy { WikipediaSearchClient() }

/**
 * Search the explicitly selected Wikipedia edition, without storing the query anywhere.
 * Choosing a result delegates to the existing article import action.
 */
@Composable
internal fun WikipediaSearchDialog(
    initialLanguage: VoiceLanguage,
    preferred: Set<VoiceLanguage>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    lookup: suspend (VoiceLanguage, String) -> List<WikipediaSuggestion> = wikipediaSearchClient::lookup,
) {
    val scope = rememberCoroutineScope()
    val controller = remember(scope, initialLanguage) {
        WikipediaSearchController(scope, initialLanguage, lookup)
    }
    val state by controller.state.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Find a Wikipedia article", style = MaterialTheme.typography.headlineSmall) },
        shape = RoundedCornerShape(20.dp),
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WikipediaLanguageMenu(state.language, preferred, controller::changeLanguage)
                OutlinedTextField(
                    value = state.query,
                    onValueChange = controller::changeQuery,
                    label = { Text("Article title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("WikipediaQuery"),
                )
                Text(
                    "Search suggestions come from Wikipedia; narration stays on your device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                WikipediaSearchResults(state.result, controller::retry, onSelect)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Keep all model languages available, listing preferred languages first. */
@Composable
private fun WikipediaLanguageMenu(
    language: VoiceLanguage,
    preferred: Set<VoiceLanguage>,
    onLanguage: (VoiceLanguage) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val languages = remember(preferred) {
        VoiceLanguage.entries.sortedByDescending { it in preferred }
    }
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().testTag("WikipediaLanguage"),
        ) {
            Text("${language.title} Wikipedia", modifier = Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            languages.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.title) },
                    onClick = { expanded = false; onLanguage(option) },
                )
            }
        }
    }
}

/** Show only results for the current edit, and distinguish an empty result from a network failure. */
@Composable
private fun WikipediaSearchResults(
    result: WikipediaSearchResult,
    onRetry: () -> Unit,
    onSelect: (String) -> Unit,
) {
    when (result) {
        WikipediaSearchResult.ShortQuery ->
            Text("Type at least 3 characters", style = MaterialTheme.typography.bodySmall)
        WikipediaSearchResult.Loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Searching Wikipedia…", style = MaterialTheme.typography.bodySmall)
        }
        WikipediaSearchResult.Failed -> {
            Text("Could not search Wikipedia.", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry) { Text("Try again") }
        }
        is WikipediaSearchResult.Matches -> {
            if (result.suggestions.isEmpty()) Text("No matching articles")
            result.suggestions.forEachIndexed { index, suggestion ->
                WikipediaResultRow(index, suggestion, onSelect)
            }
        }
    }
}

/** A title and optional short description; neither is HTML rendered or fetched separately. */
@Composable
private fun WikipediaResultRow(index: Int, suggestion: WikipediaSuggestion, onSelect: (String) -> Unit) {
    OutlinedCard(
        onClick = { onSelect(suggestion.url) },
        modifier = Modifier.fillMaxWidth().testTag("WikipediaSuggestion:$index"),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Text(
                suggestion.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            suggestion.description?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
