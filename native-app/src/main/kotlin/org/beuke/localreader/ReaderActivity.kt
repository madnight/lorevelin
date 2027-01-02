package org.beuke.localreader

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        // UI collection stays on Android's main dispatcher even under the v1 Compose test clock.
        val lib by app.library.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
        val playback by app.playback.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
        val preferredSegmentation by app.readerSegmentation.collectAsStateWithLifecycle(
            context = Dispatchers.Main.immediate,
        )
        val playbackPreferences by app.playbackPreferences.collectAsStateWithLifecycle(
            context = Dispatchers.Main.immediate,
        )
        val startupError by app.startupError.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
        val export by app.export.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
        val scope = rememberCoroutineScope()
        var error by remember { mutableStateOf<String?>(null) }
        val controller by rememberReaderController(context) { error = it }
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
        var draft by remember { mutableStateOf(ReaderImportDraft()) }
        val importState by app.imports.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
        val importStatus = (importState as? ImportState.Running)?.message
        var deleting by remember { mutableStateOf<Article?>(null) }
        var voiceMenu by remember { mutableStateOf(false) }
        var chaptersOpen by remember { mutableStateOf(false) }
        var sliderPreview by remember { mutableStateOf<Float?>(null) }
        val article = lib.articles.firstOrNull { it.id == selected }
        val follow = rememberReaderFollow(readerPlan, selected, article?.progress ?: 0.0, playback) {
            app.playback.value
        }
        val activeAnchor = follow.anchor
        val activeImport = importStatus != null
        val blockingExport = export is ExportState.Running || export is ExportState.Saving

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
                        } catch (e: CancellationException) {
                            throw e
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
            val token = follow.navigation.next()
            command(kind, bundle) {
                if (selected == id && follow.navigation.isCurrent(token)) follow.resume()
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
                follow.resume()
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
            follow.reset()
            sliderPreview = null
        }
        LaunchedEffect(importState, lib.articles) {
            when (val result = importState) {
                is ImportState.Done ->
                    lib.articles
                        .firstOrNull { it.id == result.articleId }
                        ?.let {
                            choose(it)
                            draft = ReaderImportDraft()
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
                is IncomingContent.Text -> draft = ReaderImportDraft.fromShared(item.value, item.allowUrlImport)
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
                    // documentPlan performs disk work on IO; transfer its ownership on Main.
                    withContext(Dispatchers.Main.immediate) {
                        val plan = documentPlan(app.library, article, context.cacheDir, segmentation)
                        loadedPlan = LoadedPlan(article.id, plan)
                    }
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
                        onAdd = { draft = draft.copy(mode = ReaderImportMode.CHOOSE) },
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
                        onAdd = { draft = draft.copy(mode = ReaderImportMode.CHOOSE) },
                        canSearchWikipedia = lib.ready && !activeImport && !blockingExport,
                        onWikipedia = { draft = draft.copy(mode = ReaderImportMode.WIKIPEDIA) },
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
                        follow.window,
                        highlightIndex = activeAnchor?.index,
                        followTarget = activeAnchor.takeIf { follow.state.following && sliderPreview == null },
                        following = follow.state.following,
                        followRequest = follow.state.request,
                        onManualScroll = { follow.detach() },
                        onWindow = { follow.detach(it) },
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
                                                    model = voice.model,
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
        val preferred = if (draft.mode == ReaderImportMode.WIKIPEDIA) ReaderVoicePreferences.preferredLanguages(context)
        else emptySet()
        if (draft.mode == ReaderImportMode.WIKIPEDIA) {
            WikipediaSearchDialog(
                initialLanguage = defaultWikipediaLanguage(LocalConfiguration.current.locales[0], preferred),
                preferred = preferred,
                onDismiss = { draft = draft.copy(mode = null) },
                onSelect = { url ->
                    if (!activeImport && !blockingExport) {
                        draft = draft.copy(mode = null)
                        app.imports.url(url)
                    }
                },
            )
        } else draft.mode?.let {
            AddArticleDialog(
                draft,
                activeImport,
                onMode = { draft = draft.copy(mode = it) },
                onTitle = { draft = draft.copy(title = it) },
                onInput = { value ->
                    val edit = draft.edit(value)
                    draft = edit.draft
                    edit.error?.let { error = it }
                },
                onClear = { draft = draft.copy(text = "") },
                onBook = {
                    draft = draft.copy(mode = null)
                    bookPicker.launch(arrayOf(
                        "application/pdf", "application/epub+zip", "text/plain", "text/html",
                        "application/xhtml+xml", "text/markdown", "text/x-markdown", "application/markdown",
                    ))
                },
                onConfirm = {
                    val submitted = draft
                    if (submitted.canSubmit && !activeImport && !blockingExport) {
                        when (submitted.mode) {
                            ReaderImportMode.TEXT -> app.imports.text(
                                ImportedArticle(submitted.title, submitted.text, VoiceLanguage.detect(submitted.text)),
                            )
                            ReaderImportMode.URL -> app.imports.url(submitted.url)
                            else -> Unit
                        }
                    }
                },
                onDismiss = { if (!activeImport) draft = draft.copy(mode = null) },
                onCancel = {
                    app.imports.cancel()
                    draft = ReaderImportDraft()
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
