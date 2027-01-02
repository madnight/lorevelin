package org.beuke.localreader

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_EDITABLE_CHARS = 50_000
private val readerFollowSaver = listSaver<ReaderFollowState, Int>(
    save = { listOf(if (it.following) 1 else 0, it.manualWindow, it.request) },
    restore = { ReaderFollowState(it[0] == 1, it[1], it[2]) },
)

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)
/** Native Android activity hosting the Compose reader interface. */
@UnstableApi
class ReaderActivity : ComponentActivity() {
    private val incoming = mutableStateOf<IncomingContent?>(null)
    private data class LoadedPlan(val articleId: String, val plan: ReadingPlan)

    /** Install the native Compose interface and process an optional shared-text intent. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null || savedInstanceState.getBoolean("pendingShare")) receiveShare(intent)
        setContent {
            val darkMode = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkMode
                    isAppearanceLightNavigationBars = !darkMode
                }
            }
            LorevelinTheme(darkMode) { ReaderScreen(incoming.value) { incoming.value = null } }
        }
    }

    /** Process shared text arriving while the reader activity already exists. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
    }

    /** Do not reimport already consumed external content when the activity is recreated. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("pendingShare", incoming.value != null)
    }

    /** Extract text from an Android share intent without changing library state. */
    private fun receiveShare(intent: Intent?) {
        incoming.value = parseIncomingContent(this, intent)
    }

    /**
     * Observe application state, own UI-only inputs and route user actions to the native services.
     */
    @Composable
    private fun ReaderScreen(shared: IncomingContent?, consumed: () -> Unit) {
        val context = LocalContext.current
        val app = context.graph
        val lib by app.library.state.collectAsStateWithLifecycle()
        val playback by app.playback.collectAsStateWithLifecycle()
        val preferredSegmentation by app.readerSegmentation.collectAsStateWithLifecycle()
        val playbackPreferences by app.playbackPreferences.collectAsStateWithLifecycle()
        val startupError by app.startupError.collectAsStateWithLifecycle()
        val export by app.export.state.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        var controller by remember { mutableStateOf<MediaController?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var loadedPlan by remember { mutableStateOf<LoadedPlan?>(null) }
        val segmentation = if (selected != null && playback.articleId == selected) playback.segmentation
            else preferredSegmentation
        val readerPlan = loadedPlan?.takeIf { it.articleId == selected && it.plan.mode == segmentation }?.plan
        val readerText = readerPlan?.segments.orEmpty()
        DisposableEffect(loadedPlan) {
            val oldPlan = loadedPlan?.plan
            onDispose { oldPlan?.close() }
        }
        var filter by rememberSaveable { mutableIntStateOf(0) }
        var addMode by remember { mutableStateOf<String?>(null) }
        var input by remember { mutableStateOf("") }
        var largeText by remember { mutableStateOf<String?>(null) }
        var title by remember { mutableStateOf("") }
        val importState by app.imports.state.collectAsStateWithLifecycle()
        val importStatus = (importState as? ImportState.Running)?.message
        var deleting by remember { mutableStateOf<Article?>(null) }
        var voiceMenu by remember { mutableStateOf(false) }
        var chaptersOpen by remember { mutableStateOf(false) }
        var sliderPreview by remember { mutableStateOf<Float?>(null) }
        var follow by rememberSaveable(selected, stateSaver = readerFollowSaver) {
            mutableStateOf(ReaderFollowState())
        }
        val navigation = remember { ReaderNavigationIntent() }
        val article = lib.articles.firstOrNull { it.id == selected }
        val activeAnchor = activeReaderAnchor(readerPlan, selected, playback)
        val savedIndex = remember(readerPlan) { savedReaderIndex(readerPlan, article?.progress ?: 0.0) }
        var lastAnchor by remember(readerPlan) { mutableStateOf<ReaderPlaybackAnchor?>(null) }
        SideEffect {
            if (activeAnchor != null && lastAnchor != activeAnchor) lastAnchor = activeAnchor
        }
        // While the service replaces its playlist, retain the last real window, not a stale checkpoint.
        val viewWindow = follow.window(activeAnchor?.index ?: lastAnchor?.index ?: savedIndex, readerText.size)
        fun detachFollow(window: Int = viewWindow) {
            navigation.next()
            follow = follow.detach(window)
        }
        fun attachFollow() {
            navigation.next()
            follow = follow.resume()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            // If collection has not caught up yet, its next anchor change will align the reader.
            if (activeAnchor != null && activeAnchor == activeReaderAnchor(readerPlan, selected, app.playback.value))
                follow = follow.refresh()
        }
        val activeImport = importStatus != null
        val blockingExport = export is ExportState.Running || export is ExportState.Saving

        DisposableEffect(Unit) {
            val future =
                MediaController.Builder(
                        context,
                        SessionToken(context, ComponentName(context, ReadingService::class.java)),
                    )
                    .buildAsync()
            future.addListener(
                {
                    try {
                        controller = future.get()
                    } catch (e: Exception) {
                        error = e.message ?: "Could not connect to playback service"
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
            onDispose { MediaController.releaseFuture(future) }
        }
        /** Send a media-session command and report its asynchronous result on the UI scope. */
        fun command(kind: SessionCommand, bundle: Bundle, after: (() -> Unit)? = null) {
            val c =
                controller
                    ?: run {
                        error = "Playback service is starting"
                        return
                    }
            val future = c.sendCustomCommand(kind, bundle)
            future.addListener(
                {
                    scope.launch {
                        try {
                            val response = future.get()
                            if (response.resultCode == 0) after?.invoke()
                            else error = "Playback command failed. Check player status."
                        } catch (e: Exception) {
                            error = e.message ?: "Playback command failed"
                        }
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }
        /** Follow only an accepted seek/step, and never override a later manual gesture. */
        fun navigate(id: String, kind: SessionCommand, bundle: Bundle) {
            val token = navigation.next()
            command(kind, bundle) {
                if (selected == id && navigation.isCurrent(token)) attachFollow()
            }
        }
        /** Explicit Play/Resume reattaches even when the real playlist index has not changed. */
        fun toggleReader(a: Article) {
            val latest = app.playback.value
            val activeHere = latest.articleId == a.id
            val canResume = !a.complete && latest.progress < 1.0 &&
                !latest.message.startsWith("Playback error")
            if (activeHere && latest.playing) controller?.pause()
            else {
                attachFollow()
                if (activeHere && canResume) controller?.play()
                else command(
                    ReaderCommands.OPEN,
                    Bundle().apply {
                        putString("id", a.id)
                        putBoolean("play", true)
                    },
                )
            }
        }
        /** Use the serialized service command whether an article is open or in the library. */
        fun mark(a: Article, complete: Boolean) {
            command(
                ReaderCommands.MARK,
                Bundle().apply {
                    putString("id", a.id)
                    putBoolean("complete", complete)
                },
            )
        }
        /** Select an article and reset transient reader navigation state. */
        fun choose(a: Article) {
            chaptersOpen = false
            selected = a.id
            navigation.next()
            follow = ReaderFollowState()
            sliderPreview = null
        }
        LaunchedEffect(importState, lib.articles) {
            when (val result = importState) {
                is ImportState.Done ->
                    lib.articles
                        .firstOrNull { it.id == result.articleId }
                        ?.let {
                            choose(it)
                            addMode = null
                            input = ""
                            largeText = null
                            title = ""
                            app.imports.acknowledge()
                        }
                is ImportState.Failed -> {
                    error = result.message
                    app.imports.acknowledge()
                }
                else -> Unit
            }
        }
        val bookPicker =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    if (playback.articleId != null)
                        command(ReaderCommands.CLOSE, Bundle.EMPTY) { app.imports.book(uri) }
                    else app.imports.book(uri)
                }
            }
        val savePicker =
            rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("audio/wav")
            ) { uri ->
                if (uri != null) app.export.save(uri)
            }
        LaunchedEffect(shared) {
            when (val item = shared) {
                is IncomingContent.Document -> {
                    if (blockingExport || activeImport) error = "Finish the current operation before importing a file."
                    else if (playback.articleId != null)
                        command(ReaderCommands.CLOSE, Bundle.EMPTY) { app.imports.book(item.uri, item.mimeType) }
                    else app.imports.book(item.uri, item.mimeType)
                }
                is IncomingContent.Text -> {
                    if (item.value.length > MAX_EDITABLE_CHARS) {
                        largeText = item.value
                        input = ""
                        addMode = "text"
                    } else {
                        val link = sharedArticleUrl(item.value).takeIf { item.allowUrlImport }
                        input = link ?: item.value
                        largeText = null
                        addMode = if (link != null) "url" else "text"
                    }
                }
                is IncomingContent.Rejected -> error = item.message
                null -> Unit
            }
            if (shared != null) consumed()
        }
        LaunchedEffect(article?.id, segmentation) {
            loadedPlan = null
            chaptersOpen = false
            sliderPreview = null
            if (article != null) {
                try {
                    val plan = documentPlan(app.library, article, context.cacheDir, segmentation)
                    loadedPlan = LoadedPlan(article.id, plan)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: "Could not open article"
                }
            }
        }
        BackHandler(selected != null) { chaptersOpen = false; selected = null }
        val currentArticle = article
        Scaffold(
            topBar = {
                Column {
                    LorevelinHeader(
                        canAdd = !activeImport && !blockingExport,
                        onAdd = { addMode = "choose" },
                    )
                    if (currentArticle == null) ReaderDestinationTabs(
                        transcribing = false,
                        onLibrary = {},
                        onTranscribe = { context.startActivity(Intent(context, TranscriptionActivity::class.java)) },
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.background,
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp)) {
                if (!lib.ready && startupError != null) {
                    Text(startupError.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = app::openLibrary) { Text("Retry opening library") }
                }
                if (activeImport) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(importStatus.orEmpty(), Modifier.weight(1f))
                        TextButton(onClick = { app.imports.cancel() }) { Text("Cancel") }
                    }
                }
                ExportStatus(
                    export,
                    onSave = { savePicker.launch(it) },
                    onCancel = app.export::cancel,
                )
                if (currentArticle == null) {
                    LibraryPanel(
                        lib,
                        filter,
                        startupError,
                        playback,
                        blockingExport,
                        onFilter = { filter = it },
                        onChoose = ::choose,
                        onDelete = { deleting = it },
                        onMarkComplete = { mark(it, true) },
                        onFavorite = { item ->
                            scope.launch {
                                try {
                                    app.library.setFavorite(item.id, !item.favorite)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message ?: "Could not update favorite"
                                }
                            }
                        },
                        onBlocked = { error = "Finish or cancel audio export first." },
                        onToggle = {
                            if (playback.playing) controller?.pause() else controller?.play()
                        },
                        onBatterySettings = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                )
                            } catch (e: Exception) {
                                android.util.Log.w(
                                    "LorevelinSettings",
                                    "Could not open battery settings",
                                    e,
                                )
                                error =
                                    "Open Android Settings > Apps > Lorevelin > Battery " +
                                        "to review background restrictions."
                            }
                        },
                        onAdd = { addMode = "choose" },
                        canSearchWikipedia = lib.ready && !activeImport && !blockingExport,
                        onWikipedia = { addMode = "wikipedia" },
                        onVoiceSettings = {
                            context.startActivity(Intent(context, SystemTtsSettingsActivity::class.java))
                        },
                    )
                } else {
                    val isCurrent = playback.articleId == currentArticle.id
                    val position =
                        sliderPreview
                            ?: (if (isCurrent) playback.progress else currentArticle.progress)
                                .toFloat()
                                .coerceIn(0f, 1f)
                    val playing = isCurrent && playback.playing
                    ReaderArticleContent(
                        readerPlan,
                        currentArticle.id,
                        segmentation,
                        viewWindow,
                        highlightIndex = activeAnchor?.index,
                        followTarget = activeAnchor.takeIf { follow.following && sliderPreview == null },
                        following = follow.following,
                        followRequest = follow.request,
                        onManualScroll = { detachFollow() },
                        onWindow = { detachFollow(it) },
                        onSeek = { index ->
                            readerPlan?.let { plan ->
                                navigate(
                                    currentArticle.id,
                                    ReaderCommands.SEEK,
                                    Bundle().apply {
                                        putString("id", currentArticle.id)
                                        putDouble("progress", plan.progress(Position(index, 0.0)))
                                        putBoolean("play", playing)
                                    },
                                )
                            }
                        },
                        header = {
                            TextButton(
                                onClick = { chaptersOpen = false; selected = null },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            ) {
                                Text("←")
                                Spacer(Modifier.width(4.dp))
                                Text("Library")
                            }
                            Text(
                                articleSource(currentArticle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                currentArticle.title,
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            if (readerPlan?.chapters?.isNotEmpty() == true) {
                                TextButton(onClick = { chaptersOpen = true }) { Text("Chapters / pages") }
                            }
                            VoiceSelector(
                                currentArticle,
                                voiceMenu,
                                onExpanded = { voiceMenu = it },
                                onVoice = { voice ->
                                    voiceMenu = false
                                    scope.launch {
                                        if (isCurrent)
                                            command(
                                                ReaderCommands.VOICE,
                                                Bundle().apply {
                                                    putString("id", currentArticle.id)
                                                    putString("voice", voice.id)
                                                },
                                            )
                                        else
                                            try {
                                                app.library.checkpoint(
                                                    currentArticle.id,
                                                    currentArticle.progress,
                                                    currentArticle.complete,
                                                    voice.id,
                                                    activate = false,
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                error = e.message ?: "Could not save voice"
                                            }
                                    }
                                },
                            )
                        },
                        controls = {
                            val segment =
                                if (activeAnchor != null && sliderPreview == null) activeAnchor.index
                                else readerPlan?.seek(position.toDouble())?.index ?: 0
                            ReaderPlayerPanel(
                                adjustedListeningSeconds(currentArticle.seconds, playbackPreferences.speed),
                                position,
                                playing,
                                isCurrent,
                                enabled = !blockingExport && !activeImport && controller != null,
                                status = if (isCurrent) playback.message else "Ready to listen.",
                                segment = segment,
                                totalSegments = readerText.size,
                                preferences = playbackPreferences,
                                onSpeed = { speed ->
                                    command(ReaderCommands.SPEED, Bundle().apply { putFloat("speed", speed) })
                                },
                                onSleep = { minutes ->
                                    command(ReaderCommands.SLEEP, Bundle().apply { putInt("minutes", minutes) })
                                },
                                onPosition = { sliderPreview = it },
                                onPositionFinished = {
                                    val requested = sliderPreview
                                    if (requested != null)
                                        navigate(
                                            currentArticle.id,
                                            ReaderCommands.SEEK,
                                            Bundle().apply {
                                                putString("id", currentArticle.id)
                                                putDouble("progress", requested.toDouble())
                                                putBoolean("play", playing)
                                            },
                                        )
                                    sliderPreview = null
                                },
                                onPrevious = {
                                    navigate(
                                        currentArticle.id,
                                        ReaderCommands.STEP,
                                        Bundle().apply { putInt("delta", -1) },
                                    )
                                },
                                onNext = {
                                    navigate(
                                        currentArticle.id,
                                        ReaderCommands.STEP,
                                        Bundle().apply { putInt("delta", 1) },
                                    )
                                },
                                onToggle = { toggleReader(currentArticle) },
                            )
                        },
                        actions = {
                            ArticleActionRow(
                                currentArticle.complete,
                                canExport =
                                    !blockingExport &&
                                        !activeImport &&
                                        export !is ExportState.Ready,
                                canDelete = !blockingExport,
                                onExport = {
                                    if (playback.articleId != null)
                                        command(ReaderCommands.CLOSE, Bundle.EMPTY) {
                                            app.export.start(currentArticle)
                                        }
                                    else app.export.start(currentArticle)
                                },
                                onMark = { mark(currentArticle, !currentArticle.complete) },
                                onDelete = { deleting = currentArticle },
                            )
                        },
                    )
                }
            }
        }
        val preferred = if (addMode == "wikipedia") ReaderVoicePreferences.preferredLanguages(context)
        else emptySet()
        if (addMode == "wikipedia") {
            WikipediaSearchDialog(
                initialLanguage = defaultWikipediaLanguage(LocalConfiguration.current.locales[0], preferred),
                preferred = preferred,
                onDismiss = { addMode = null },
                onSelect = { url ->
                    if (!activeImport && !blockingExport) {
                        addMode = null
                        app.imports.url(url)
                    }
                },
            )
        } else addMode?.let { mode ->
            AddArticleDialog(
                mode,
                title,
                input,
                largeText,
                activeImport,
                onMode = { addMode = it },
                onTitle = { title = it },
                onInput = { value ->
                    when {
                        value.length > ReadingPlan.MAX_TEXT ->
                            error = "Text exceeds the two-million-character limit"
                        mode == "text" && value.length > MAX_EDITABLE_CHARS -> {
                            largeText = value
                            input = ""
                        }
                        mode == "url" && value.length > 4096 -> error = "URL too long"
                        else -> input = value
                    }
                },
                onClear = {
                    largeText = null
                    input = ""
                },
                onBook = {
                    addMode = null
                    bookPicker.launch(arrayOf(
                        "application/pdf", "application/epub+zip", "text/plain", "text/html",
                        "application/xhtml+xml", "text/markdown", "text/x-markdown", "application/markdown",
                    ))
                },
                onConfirm = {
                    if (mode == "text") {
                        val value = largeText ?: input
                        app.imports.text(ImportedArticle(title, value, VoiceLanguage.detect(value)))
                    } else app.imports.url(input)
                },
                onDismiss = { if (!activeImport) addMode = null },
                onCancel = {
                    app.imports.cancel()
                    addMode = null
                    largeText = null
                    input = ""
                },
            )
        }
        deleting?.let { a ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("Delete article?") },
                text = { Text(a.title) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deleting = null
                            val remove = {
                                scope.launch {
                                    try {
                                        app.library.delete(a.id)
                                        if (selected == a.id) { chaptersOpen = false; selected = null }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        error = e.message
                                    }
                                }
                                Unit
                            }
                            if (playback.articleId == a.id)
                                command(ReaderCommands.CLOSE, Bundle.EMPTY, remove)
                            else remove()
                        }
                    ) {
                        Text("Delete")
                    }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            )
        }
        if (chaptersOpen && currentArticle != null) {
            ChapterPicker(readerPlan?.chapters.orEmpty(), onDismiss = { chaptersOpen = false }) { chapter ->
                chaptersOpen = false
                readerPlan?.let { plan ->
                    navigate(currentArticle.id, ReaderCommands.SEEK, Bundle().apply {
                        putString("id", currentArticle.id)
                        putDouble("progress", plan.progress(Position(chapter.segment, 0.0)))
                        putBoolean("play", playback.articleId == currentArticle.id && playback.playing)
                    })
                }
            }
        }
        error?.let { msg ->
            AlertDialog(
                onDismissRequest = { error = null },
                title = { Text("Lorevelin") },
                text = { Text(msg) },
                confirmButton = { TextButton(onClick = { error = null }) { Text("Close") } },
            )
        }
    }
}
