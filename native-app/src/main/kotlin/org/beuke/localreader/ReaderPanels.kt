package org.beuke.localreader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val PERCENT_SCALE = 100
private const val WINDOW_SEGMENTS = 100
private const val READER_HEADER_ITEMS = 2
private const val READER_PAGED_HEADER_ITEMS = 3
private const val MIN_STICKY_HEIGHT_DP = 480
private const val MAX_STICKY_FONT_SCALE = 1.4f
private const val PREVIEW_CHARS = 400

internal fun readerWindowStart(index: Int) = index / WINDOW_SEGMENTS * WINDOW_SEGMENTS

/**
 * The original brand bar: green logo, title, private narration subtitle and rectangular Add button.
 */
@Composable
internal fun LorevelinHeader(
    canAdd: Boolean,
    onAdd: (() -> Unit)?,
    subtitle: String = "Private, offline narration",
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surface) {
        Column(Modifier.statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(colors.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("◉", fontSize = 26.sp, color = colors.onPrimary)
                }
                Column(Modifier.weight(1f)) {
                    Text("Lorevelin", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    Text(
                        subtitle,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onAdd != null) Button(
                    onClick = onAdd,
                    enabled = canAdd,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    Text("＋", fontSize = 17.sp)
                    Spacer(Modifier.width(4.dp))
                    Text("Add")
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
        }
    }
}

/**
 * Show a source hint for a pasted text, local document or website without exposing raw URL
 * credentials.
 */
internal fun articleSource(article: Article): String =
    article.url?.let { runCatching { URI(it).host }.getOrNull() } ?: "Local text"

/** Apply the original card border, rounded surface and light-mode shadow. */
@Composable
internal fun OriginalCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = if (isSystemInDarkTheme()) 0.dp else 6.dp,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

/** Render the original library cards, filters and footer, retaining long-press article actions. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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
    onFavorite: (Article) -> Unit,
    onMarkComplete: (Article) -> Unit,
    onBlocked: () -> Unit,
    onToggle: () -> Unit,
    onBatterySettings: () -> Unit,
    onAdd: () -> Unit,
    canSearchWikipedia: Boolean,
    onWikipedia: () -> Unit,
    onVoiceSettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val playbackSettings by LocalContext.current.graph.playbackPreferences.collectAsStateWithLifecycle()
    val visible = remember(lib.articles, filter) { libraryArticles(lib.articles, filter) }
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth().testTag("LibraryList"),
        contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { LibraryHeading(lib.articles.size, onVoiceSettings) }
        item {
            OutlinedButton(
                onClick = onWikipedia,
                enabled = canSearchWikipedia,
                modifier = Modifier.fillMaxWidth().testTag("WikipediaSearch"),
            ) { Text("Search Wikipedia") }
        }
        item { LibraryFilters(filter, onFilter) }
        if (!lib.ready && startupError == null) item { CircularProgressIndicator() }
        else if (lib.ready && lib.articles.isEmpty())
            item { EmptyLibrary(blockingExport, onAdd) }
        else if (visible.isEmpty())
            item {
                Text(
                    "No articles in this view.",
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        items(visible, key = { it.id }) { a ->
            LibraryArticleCard(
                a,
                if (playback.articleId == a.id) playback.progress else a.progress,
                playbackSettings.speed,
                onChoose,
                onFavorite,
                onMarkComplete,
                onDelete = { if (!blockingExport) onDelete(it) else onBlocked() },
            )
        }
        if (playback.articleId != null)
            item {
                OriginalCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            playback.message,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = onToggle) {
                            Text(if (playback.playing) "Pause" else "Resume")
                        }
                    }
                }
            }
        item { ReaderFooter(onBatterySettings) }
    }
}

/** Display the number of stored articles independently of the current filter. */
@Composable
private fun LibraryHeading(count: Int, onVoiceSettings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Your library", style = MaterialTheme.typography.headlineSmall)
            Text(
                "${count} ${if(count==1)"article" else "articles"}",
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        TextButton(onClick = onVoiceSettings, modifier = Modifier.testTag("VoiceSettings")) {
            Text("Settings")
        }
    }
}

/** Display the existing selection tabs without changing the saved filter index. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryFilters(filter: Int, onFilter: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("All", "In progress", "Completed", "Favorites").forEachIndexed { index, name ->
            val selected = filter == index
            Box(
                Modifier.testTag("LibraryFilter:$index")
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) colors.secondaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
                    .selectable(
                        selected = selected,
                        role = Role.Tab,
                        onClick = { onFilter(index) },
                    )
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Display the initial empty-library invitation. */
@Composable
private fun EmptyLibrary(blockingExport: Boolean, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("▤", fontSize = 44.sp, color = colors.primary)
        Text(
            "Make time for reading.",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Text(
            "Add a Wikipedia article, webpage, PDF, EPUB or your own text. Narration stays on your device.",
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        Button(onClick = onAdd, enabled = !blockingExport) {
            Text("Add your first article")
        }
    }
}

/** Render one stable-key article card and its independent playback and menu state. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryArticleCard(
    a: Article,
    n: Double,
    speed: Float,
    onChoose: (Article) -> Unit,
    onFavorite: (Article) -> Unit,
    onMarkComplete: (Article) -> Unit,
    onDelete: (Article) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val status = if (a.complete) "Completed" else if (n > 0) "In progress" else "Unread"
    var menuOpen by remember { mutableStateOf(false) }
    OriginalCard(
        modifier =
            Modifier.testTag("LibraryCard:${a.id}").combinedClickable(
                onClick = { onChoose(a) },
                onLongClickLabel = "Article actions",
                onLongClick = { menuOpen = true },
            )
    ) {
        LibraryCardTitle(
            a, menuOpen, { menuOpen = it }, onFavorite, onMarkComplete, onDelete,
        )
        Text(
            "${articleSource(a)} · ${a.language.title}",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "${clock(adjustedListeningSeconds(a.seconds, speed))} total",
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        Box(
            Modifier.fillMaxWidth()
                .padding(top = 10.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.outlineVariant)
        ) {
            Box(
                Modifier.fillMaxWidth(n.toFloat().coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(colors.primary)
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                status,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            Text(
                "${(n * PERCENT_SCALE).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

/** Keep the menu anchored to the accessible action button and share it with long press. */
@Composable
private fun LibraryCardTitle(
    a: Article,
    menuOpen: Boolean,
    onMenuOpen: (Boolean) -> Unit,
    onFavorite: (Article) -> Unit,
    onMarkComplete: (Article) -> Unit,
    onDelete: (Article) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            a.title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (a.favorite) Text(
            "★",
            color = colors.primary,
            modifier = Modifier.semantics { contentDescription = "Favorite" },
        )
        Box {
            IconButton(
                onClick = { onMenuOpen(true) },
                modifier = Modifier.testTag("ArticleActions:${a.id}")
                    .semantics { contentDescription = "Article actions" },
            ) {
                Text("⋮", fontSize = 24.sp)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenuOpen(false) }) {
                if (!a.complete) DropdownMenuItem(
                    text = { Text("Mark as completed") },
                    onClick = { onMenuOpen(false); onMarkComplete(a) },
                )
                DropdownMenuItem(
                    text = { Text(if (a.favorite) "Remove from favorites" else "Add to favorites") },
                    onClick = { onMenuOpen(false); onFavorite(a) },
                )
                DropdownMenuItem(
                    text = { Text("Remove article") },
                    onClick = {
                        onMenuOpen(false)
                        onDelete(a)
                    },
                )
            }
        }
    }
}

/** Show the original privacy footer with accurate native engine and license information. */
@Composable
internal fun ReaderFooter(onBatterySettings: (() -> Unit)? = null) {
    var about by remember { mutableStateOf(false) }
    val model by rememberSpeechModel(LocalContext.current)
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "${model.title} · Local CPU · No account or cloud speech API",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        PausePacingSelector()
        TextButton(onClick = { about = true }) {
            Text("About & licenses", style = MaterialTheme.typography.labelMedium)
        }
        if (onBatterySettings != null) {
            Text(
                "If playback stops when the screen is off, check Android’s battery optimization settings.",
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
            TextButton(onClick = onBatterySettings) { Text("Battery optimization settings") }
        }
    }
    if (about)
        AlertDialog(
            onDismissRequest = { about = false },
            title = { Text("About Lorevelin") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Text, OCR, voice synthesis and listening progress remain local. " +
                            "Web content is downloaded only when requested. Original app code: MIT. " +
                            "KittenTTS Nano & Mini: Apache 2.0. eSpeak NG: GPL-3.0-or-later. " +
                            "ONNX Runtime: MIT. Full notices and corresponding source are available in the repository."
                    )
                }
            },
            confirmButton = { TextButton(onClick = { about = false }) { Text("Close") } },
        )
}

/** Bound the visible sentence list and group contiguous sentences into paragraphs. */
internal fun visibleParagraphs(
    segments: List<Segment>,
    offset: Int,
): List<List<IndexedValue<Segment>>> {
    val start = offset.coerceIn(0, segments.size)
    val result = mutableListOf<MutableList<IndexedValue<Segment>>>()
    for (index in start until minOf(start + WINDOW_SEGMENTS, segments.size)) {
        val segment = segments[index]
        if (result.isEmpty() || segment.paragraph) result.add(mutableListOf())
        result.last().add(IndexedValue(index, segment))
    }
    return result.map { it.toList() }
}

private data class VisibleReaderWindow(
    val plan: ReadingPlan?, val offset: Int, val paragraphs: List<List<IndexedValue<Segment>>>,
)

/** Tag asynchronous windows with their source plan and offset so stale paragraphs cannot reappear. */
@Composable
private fun rememberVisibleParagraphs(plan: ReadingPlan?, offset: Int): List<List<IndexedValue<Segment>>> {
    val window by produceState<VisibleReaderWindow?>(null, plan, offset) {
        val paragraphs = withContext(Dispatchers.IO) {
            try {
                visibleParagraphs(plan?.segments.orEmpty(), offset)
            } catch (_: IOException) {
                ensureActive()
                emptyList()
            }
        }
        withContext(Dispatchers.Main.immediate) { value = VisibleReaderWindow(plan, offset, paragraphs) }
    }
    return window?.takeIf { it.plan === plan && it.offset == offset }?.paragraphs.orEmpty()
}

/** Keep the player panel sticky while long documents, heading and actions remain scrollable. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.ReaderArticleContent(
    plan: ReadingPlan?,
    articleId: String,
    segmentation: ReaderSegmentation,
    viewWindow: Int,
    highlightIndex: Int?,
    followTarget: ReaderPlaybackAnchor?,
    following: Boolean,
    followRequest: Int,
    onManualScroll: () -> Unit,
    onWindow: (Int) -> Unit,
    onSeek: (Int) -> Unit,
    header: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val readerText = plan?.segments.orEmpty()
    val paragraphs = rememberVisibleParagraphs(plan, viewWindow)
    val listState = key(articleId, segmentation) { rememberLazyListState() }
    var playerHeight by remember(listState) { mutableIntStateOf(0) }
    var viewportSize by remember(listState) { mutableStateOf(IntSize.Zero) }
    val layouts = remember(plan, viewWindow) { mutableStateMapOf<Int, TextLayoutResult>() }
    val stickyControls =
        LocalConfiguration.current.screenHeightDp >= MIN_STICKY_HEIGHT_DP &&
            LocalConfiguration.current.fontScale <= MAX_STICKY_FONT_SCALE
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth().testTag("ReaderBody")
            .then(readerManualScroll(onManualScroll))
            .onSizeChanged { viewportSize = it }
            .semantics { stateDescription = if (following) "Following playback" else "Manual scrolling" },
        state = listState,
        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "reader-heading") { Column { header() } }
        if (stickyControls)
            stickyHeader(key = "reader-controls") { ReaderPinnedControls({ playerHeight = it }, controls) }
        else item(key = "reader-controls") { controls() }
        if (readerText.size > WINDOW_SEGMENTS)
            item(key = "reader-window") { ReaderWindowNavigator(viewWindow, readerText.size, onWindow) }
        items(paragraphs, key = { it.first().index }) { paragraph ->
            ReaderParagraph(paragraph, highlightIndex, onSeek) { layout ->
                layouts[paragraph.first().index] = layout
            }
        }
        item { actions() }
        item { ReaderFooter() }
    }
    FollowReaderScroll(
        listState, paragraphs, followTarget, followRequest,
        if (readerText.size > WINDOW_SEGMENTS) READER_PAGED_HEADER_ITEMS else READER_HEADER_ITEMS,
        if (stickyControls) playerHeight else 0, viewportSize, layouts,
    )
}

/** Measure the complete sticky surface, including its original gap, for scroll alignment. */
@Composable
private fun ReaderPinnedControls(onHeight: (Int) -> Unit, controls: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .onSizeChanged { onHeight(it.height) }
            .padding(top = 15.dp, bottom = 6.dp)
    ) { controls() }
}

/** Manual page changes remain browsing actions and are separate from playback seeks. */
@Composable
private fun ReaderWindowNavigator(viewWindow: Int, segmentCount: Int, onWindow: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val nextWindow = viewWindow + WINDOW_SEGMENTS
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            enabled = viewWindow > 0,
            onClick = { onWindow((viewWindow - WINDOW_SEGMENTS).coerceAtLeast(0)) },
        ) {
            Text("Previous")
        }
        Text(
            "${viewWindow + 1}–${minOf(nextWindow, segmentCount)} / ${segmentCount}",
            Modifier.weight(1f),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        TextButton(
            enabled = nextWindow < segmentCount,
            onClick = { onWindow(nextWindow) },
        ) {
            Text("Next")
        }
    }
}

/** Cache stable rich text and link identities for this paragraph; route clicks to the latest owner. */
@Composable
private fun ReaderParagraph(
    paragraph: List<IndexedValue<Segment>>, playingIndex: Int?, onSeek: (Int) -> Unit,
    onLayout: (TextLayoutResult) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val latestSeek by rememberUpdatedState(onSeek)
    val activeInParagraph = paragraph.firstOrNull { it.index == playingIndex }?.index
    val rich = remember(paragraph, activeInParagraph, colors.onSurface, colors.secondaryContainer) {
        buildAnnotatedString {
            paragraph.forEachIndexed { i, entry ->
                if (i > 0) append(' ')
                val background = if (entry.index == activeInParagraph) colors.secondaryContainer
                    else androidx.compose.ui.graphics.Color.Transparent
                withLink(
                    LinkAnnotation.Clickable(
                        tag = entry.index.toString(),
                        styles = TextLinkStyles(style = SpanStyle(color = colors.onSurface, background = background)),
                        linkInteractionListener = { latestSeek(entry.index) },
                    )
                ) {
                    append(entry.value.text)
                }
            }
        }
    }
    Text(
        rich,
        modifier = Modifier.fillMaxWidth().testTag("ReaderParagraph:${paragraph.first().index}")
            .semantics {
                activeInParagraph?.let { stateDescription = "Current reading passage ${it + 1}" }
            },
        style = MaterialTheme.typography.bodyLarge,
        color = colors.onSurface,
        onTextLayout = onLayout,
    )
}

/** Present native voice selection while retaining the original reader heading hierarchy. */
@Composable
internal fun VoiceSelector(
    article: Article,
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    onVoice: (Voice) -> Unit,
) {
    val preview = rememberVoicePreview()
    val previewState by preview.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val model by rememberSpeechModel(context)
    val current = Voice.resolve(article.voiceFor(model), article.language, model)
    var showAll by remember(expanded) { mutableStateOf(false) }
    val languages = readerVoiceLanguages(
        article.language, current.language, ReaderVoicePreferences.preferredLanguages(context), showAll,
    )
    Box {
        OutlinedButton(
            onClick = { onExpanded(true) },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                "${current.name} · ${current.language.title}",
                style = MaterialTheme.typography.labelLarge,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = {
            preview.stop()
            onExpanded(false)
        }) {
            VoiceSampleError(previewState)
            if (languages.size < VoiceLanguage.entries.size) {
                DropdownMenuItem(text = { Text("Show all languages") }, onClick = { showAll = true })
            }
            languages.forEach { lang ->
                model.voices(lang).forEach { name ->
                    val voice = Voice(lang, name, model)
                    Row(Modifier.widthIn(max = 320.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            preview.stop()
                            onVoice(voice)
                        }, modifier = Modifier.weight(1f, fill = false)) {
                            Text("$name · ${lang.title}")
                        }
                        VoiceSampleButton(voice, previewState, preview::toggle)
                    }
                }
            }
        }
    }
}

/** Render the original progress card, including the newer estimated-duration information. */
@Composable
internal fun ReaderPlayerPanel(
    seconds: Long,
    position: Float,
    playing: Boolean,
    isCurrent: Boolean,
    enabled: Boolean,
    status: String,
    segment: Int,
    totalSegments: Int,
    onPosition: (Float) -> Unit,
    onPositionFinished: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggle: () -> Unit,
    preferences: PlaybackPreferences = PlaybackPreferences(),
    onSpeed: (Float) -> Unit = {},
    onSleep: (Int) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    OriginalCard(modifier = Modifier.testTag("ReaderPlayerCard")) {
        Text(
            "${(position * PERCENT_SCALE).roundToInt()}% listened",
            style = MaterialTheme.typography.titleMedium,
        )
        Slider(
            position,
            onValueChange = onPosition,
            onValueChangeFinished = onPositionFinished,
            modifier = Modifier.fillMaxWidth().height(40.dp),
            colors =
                SliderDefaults.colors(
                    thumbColor = colors.primary,
                    activeTrackColor = colors.primary,
                    inactiveTrackColor = colors.outlineVariant,
                ),
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (totalSegments > 0)
                    "Sentence ${segment.coerceIn(0,totalSegments-1)+1} of $totalSegments"
                else "Preparing text",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                "${clock((seconds*position).roundToLong())} / ${clock(seconds)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        ReaderTransportRow(position, playing, isCurrent, enabled, onPrevious, onNext, onToggle)
        PlaybackOptionRow(preferences, enabled, onSpeed, onSleep)
        Text(
            status,
            Modifier.fillMaxWidth().padding(top = 9.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Render the previous, play/pause and next controls. */
@Composable
private fun ReaderTransportRow(
    position: Float,
    playing: Boolean,
    isCurrent: Boolean,
    enabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = onPrevious,
            enabled = isCurrent,
            shape = RoundedCornerShape(12.dp),
            modifier =
                Modifier.size(48.dp).semantics { contentDescription = "Previous sentence" },
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("↶", fontSize = 23.sp)
        }
        Button(
            enabled = enabled,
            onClick = onToggle,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
        ) {
            val label =
                if (playing) "Pause"
                else if (position > 0 && position < 1) "Resume" else "Listen"
            Text(if (playing) "Ⅱ" else "▶", fontSize = 15.sp)
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        FilledTonalButton(
            onClick = onNext,
            enabled = isCurrent,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Next sentence" },
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("↷", fontSize = 23.sp)
        }
    }

}

/** Compact menus keep playback settings accessible even in the pinned player. */
@Composable
private fun PlaybackOptionRow(
    preferences: PlaybackPreferences,
    enabled: Boolean,
    onSpeed: (Float) -> Unit,
    onSleep: (Int) -> Unit,
) {
    var speedExpanded by remember { mutableStateOf(false) }
    var sleepExpanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Box {
            TextButton(onClick = { speedExpanded = true }, enabled = enabled) {
                Text("Speed ${preferences.speed}×")
            }
            DropdownMenu(expanded = speedExpanded, onDismissRequest = { speedExpanded = false }) {
                playbackSpeeds.forEach { speed ->
                    DropdownMenuItem(text = { Text("$speed×") }, onClick = {
                        speedExpanded = false
                        onSpeed(speed)
                    })
                }
            }
        }
        Box {
            TextButton(onClick = { sleepExpanded = true }, enabled = enabled) {
                Text(if (preferences.sleepMinutes == 0) "Sleep timer" else "Sleep ${preferences.sleepMinutes} min")
            }
            DropdownMenu(expanded = sleepExpanded, onDismissRequest = { sleepExpanded = false }) {
                sleepTimerOptions.forEach { minutes ->
                    DropdownMenuItem(text = { Text(if (minutes == 0) "Off" else "$minutes min") }, onClick = {
                        sleepExpanded = false
                        onSleep(minutes)
                    })
                }
            }
        }
    }
}

/** Put document actions after the text, with a separate native WAV export action. */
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
    val colors = MaterialTheme.colorScheme
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedButton(
            onClick = onMark,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.outlineVariant),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.surface,
                    contentColor = colors.onSurface,
                ),
        ) {
            Text(if (complete) "Mark unread" else "Mark complete")
        }
        OutlinedButton(
            enabled = canDelete,
            onClick = onDelete,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.outlineVariant),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
        ) {
            Text("Remove article")
        }
        TextButton(enabled = canExport, onClick = onExport) { Text("Download WAV") }
    }
}

@Composable
private fun ImportChoices(onMode: (ReaderImportMode) -> Unit, onBook: () -> Unit) {
    FilledTonalButton(
        onClick = { onMode(ReaderImportMode.WIKIPEDIA) },
        modifier = Modifier.fillMaxWidth().testTag("AddWikipedia"),
    ) { Text("Wikipedia") }
    FilledTonalButton(onClick = { onMode(ReaderImportMode.URL) }, modifier = Modifier.fillMaxWidth()) {
        Text("Article URL")
    }
    FilledTonalButton(onClick = { onMode(ReaderImportMode.TEXT) }, modifier = Modifier.fillMaxWidth()) {
        Text("Pasted text")
    }
    FilledTonalButton(onClick = onBook, modifier = Modifier.fillMaxWidth()) {
        Text("PDF, EPUB or text file")
    }
}

/** Present the add-document form with the original rounded surfaces and explicit callbacks. */
@Composable
internal fun AddArticleDialog(
    draft: ReaderImportDraft,
    activeImport: Boolean,
    onMode: (ReaderImportMode) -> Unit,
    onTitle: (String) -> Unit,
    onInput: (String) -> Unit,
    onClear: () -> Unit,
    onBook: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val mode = draft.mode
    val largeText = draft.largeText
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to library", style = MaterialTheme.typography.headlineSmall) },
        shape = RoundedCornerShape(20.dp),
        containerColor = colors.surface,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mode == ReaderImportMode.CHOOSE) {
                    ImportChoices(onMode, onBook)
                } else {
                    if (mode == ReaderImportMode.TEXT)
                        OutlinedTextField(
                            draft.title,
                            onTitle,
                            label = { Text("Title (optional)") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    if (mode == ReaderImportMode.TEXT && largeText != null) {
                        Text("${largeText.length} characters ready to import.")
                        Text(largeText.take(PREVIEW_CHARS) + "…", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onClear) { Text("Clear") }
                    } else
                        OutlinedTextField(
                            draft.editable,
                            onInput,
                            label = { Text(if (mode == ReaderImportMode.URL) "HTTPS URL" else "Text") },
                            maxLines = 8,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    if (mode == ReaderImportMode.URL)
                        Text(
                            "Wikipedia articles are cleaned automatically. " +
                                "Other sites are supported where readable HTML is available.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                }
            }
        },
        confirmButton = {
            if (mode != ReaderImportMode.CHOOSE)
                Button(
                    enabled = draft.canSubmit && !activeImport,
                    onClick = onConfirm,
                ) {
                    Text("Add")
                }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** Navigate the actual chapter/page index without loading every page into the dialog. */
@Composable
internal fun ChapterPicker(chapters: List<PlanChapter>, onDismiss: () -> Unit, onChoose: (PlanChapter) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chapters / pages") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(chapters, key = { it.segment }) { chapter ->
                    TextButton(onClick = { onChoose(chapter) }, modifier = Modifier.fillMaxWidth()) {
                        Text(chapter.title, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
