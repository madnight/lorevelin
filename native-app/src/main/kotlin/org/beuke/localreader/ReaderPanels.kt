package org.beuke.localreader

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Render the filtered library and delegate all mutations to the caller. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.LibraryPanel(
    lib: LibraryState,
    filter: Int,
    startupError: String?,
    playback: PlaybackSnapshot,
    blockingExport: Boolean,
    onFilter: (Int) -> Unit,
    onChoose: (Article) -> Unit,
    onDelete: (Article) -> Unit,
    onBlocked: () -> Unit,
    onToggle: () -> Unit,
    onBatterySettings: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("All", "In progress", "Completed").forEachIndexed { i, name ->
            FilterChip(selected = filter == i, onClick = { onFilter(i) }, label = { Text(name) })
        }
    }
    if (!lib.ready && startupError == null) CircularProgressIndicator()
    else if (lib.ready && lib.articles.isEmpty())
        Text("Add a webpage, text, PDF or EPUB to your library.")
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(
            lib.articles.filter {
                filter == 0 || filter == 1 && !it.complete || filter == 2 && it.complete
            },
            key = { it.id },
        ) { a ->
            val n = if (playback.articleId == a.id) playback.progress else a.progress
            Card(
                Modifier.fillMaxWidth()
                    .combinedClickable(
                        onClick = { onChoose(a) },
                        onLongClick = { if (!blockingExport) onDelete(a) else onBlocked() },
                    )
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(a.title, style = MaterialTheme.typography.titleMedium)
                    Text("${a.language.title} · Est. ${clock(a.seconds)} total")
                    LinearProgressIndicator(
                        progress = { n.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${(n*100).roundToInt()}% · ${if(a.complete)"Completed" else if(n>0)"In progress" else "Unread"}",
                            Modifier.weight(1f),
                        )
                        TextButton(enabled = !blockingExport, onClick = { onDelete(a) }) {
                            Text("Delete")
                        }
                    }
                }
            }
        }
    }
    if (playback.articleId != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(playback.message, Modifier.weight(1f))
            TextButton(onClick = { onToggle() }) {
                Text(if (playback.playing) "Pause" else "Resume")
            }
        }
    }
    Text(
        "For interrupted screen-off playback, review Android’s battery settings.",
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = onBatterySettings) { Text("Battery optimization settings") }
}

/** Render only a bounded window of text while keeping the seek action outside the UI. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.ReaderTextWindow(
    readerText: List<Segment>,
    viewWindow: Int,
    isCurrent: Boolean,
    playbackIndex: Int,
    onWindow: (Int) -> Unit,
    onSeek: (Int) -> Unit,
) {
    if (readerText.size > 100) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                enabled = viewWindow > 0,
                onClick = { onWindow((viewWindow - 100).coerceAtLeast(0)) },
            ) {
                Text("Previous")
            }
            Text(
                "${viewWindow+1}–${minOf(viewWindow+100,readerText.size)} / ${readerText.size}",
                Modifier.weight(1f),
            )
            TextButton(
                enabled = viewWindow + 100 < readerText.size,
                onClick = { onWindow(viewWindow + 100) },
            ) {
                Text("Next")
            }
        }
    }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val start = viewWindow.coerceAtMost(readerText.size)
        val end = (start + 100).coerceAtMost(readerText.size)
        items(end - start) { relative ->
            val index = start + relative
            val seg = readerText[index]
            val selectedSegment = isCurrent && index == playbackIndex
            Text(
                seg.text,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (selectedSegment) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().combinedClickable(onClick = { onSeek(index) }),
            )
        }
    }
}

/** Present available offline voices while leaving selection and persistence to the host. */
@Composable
internal fun VoiceSelector(
    article: Article,
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    onVoice: (Voice) -> Unit,
) {
    Box {
        OutlinedButton(onClick = { onExpanded(true) }) {
            val voice = Voice.resolve(article.voice, article.language)
            Text("${voice.name} · ${voice.language.title}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpanded(false) }) {
            VoiceLanguage.entries.forEach { lang ->
                lang.voices.forEach { name ->
                    DropdownMenuItem(
                        text = { Text("$name · ${lang.title}") },
                        onClick = { onVoice(Voice(lang, name)) },
                    )
                }
            }
        }
    }
}

/** Show estimated duration and playback controls without directly accessing the media session. */
@Composable
internal fun PlaybackButtons(
    seconds: Long,
    position: Float,
    playing: Boolean,
    isCurrent: Boolean,
    enabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggle: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("${(position*100).roundToInt()}%")
        Text("Est. ${clock((seconds*position).roundToLong())} / ${clock(seconds)}")
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onPrevious, enabled = isCurrent) { Text("Previous") }
        Button(enabled = enabled, onClick = onToggle) {
            Text(if (playing) "Pause" else if (position > 0 && position < 1) "Resume" else "Listen")
        }
        TextButton(onClick = onNext, enabled = isCurrent) { Text("Next") }
    }
}

/** Wrap document actions on small screens; the host handles commands and confirmation. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArticleActionRow(
    complete: Boolean,
    canExport: Boolean,
    canDelete: Boolean,
    onExport: () -> Unit,
    onMark: () -> Unit,
    onDelete: () -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = canExport, onClick = onExport) { Text("Download WAV") }
        TextButton(onClick = onMark) { Text(if (complete) "Mark unread" else "Mark complete") }
        TextButton(enabled = canDelete, onClick = onDelete) { Text("Delete") }
    }
}

/** Present the add-document form with read-only inputs and explicit UI callbacks. */
@Composable
internal fun AddArticleDialog(
    mode: String,
    title: String,
    input: String,
    largeText: String?,
    activeImport: Boolean,
    onMode: (String) -> Unit,
    onTitle: (String) -> Unit,
    onInput: (String) -> Unit,
    onClear: () -> Unit,
    onBook: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to library") },
        text = {
            Column {
                if (mode == "choose") {
                    TextButton(onClick = { onMode("url") }) { Text("Article URL") }
                    TextButton(onClick = { onMode("text") }) { Text("Pasted text") }
                    TextButton(onClick = onBook) { Text("PDF or EPUB") }
                } else {
                    if (mode == "text")
                        OutlinedTextField(title, onTitle, label = { Text("Title (optional)") })
                    if (mode == "text" && largeText != null) {
                        Text("${largeText.length} characters ready to import.")
                        Text(largeText.take(400) + "…", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onClear) { Text("Clear") }
                    } else
                        OutlinedTextField(
                            input,
                            onInput,
                            label = { Text(if (mode == "url") "HTTPS URL" else "Text") },
                            maxLines = 8,
                        )
                }
            }
        },
        confirmButton = {
            if (mode != "choose")
                Button(
                    enabled =
                        (input.isNotBlank() || largeText?.isNotBlank() == true) && !activeImport,
                    onClick = onConfirm,
                ) {
                    Text("Add")
                }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
