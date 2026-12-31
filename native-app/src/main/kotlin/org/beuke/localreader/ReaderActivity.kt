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
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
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
    private val incoming = mutableStateOf<String?>(null)

    /** Install the native Compose interface and process an optional shared-text intent. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receiveShare(intent)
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
        receiveShare(intent)
    }

    /** Extract text from an Android share intent without changing library state. */
    private fun receiveShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND)
            incoming.value = intent.getStringExtra(Intent.EXTRA_TEXT)
    }

    /**
     * Observe application state, own UI-only inputs and route user actions to the native services.
     */
    @Composable
    private fun ReaderScreen(shared: String?, consumed: () -> Unit) {
        val context = LocalContext.current
        val app = context.graph
        val lib by app.library.state.collectAsStateWithLifecycle()
        val playback by app.playback.collectAsStateWithLifecycle()
        val playbackPreferences by app.playbackPreferences.collectAsStateWithLifecycle()
        val startupError by app.startupError.collectAsStateWithLifecycle()
        val export by app.export.state.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        var controller by remember { mutableStateOf<MediaController?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var readerPlan by remember { mutableStateOf<ReadingPlan?>(null) }
        val readerText = readerPlan?.segments.orEmpty()
        var filter by rememberSaveable { mutableIntStateOf(0) }
        var addMode by remember { mutableStateOf<String?>(null) }
        var input by remember { mutableStateOf("") }
        var largeText by remember { mutableStateOf<String?>(null) }
        var title by remember { mutableStateOf("") }
        val importState by app.imports.state.collectAsStateWithLifecycle()
        val importStatus = (importState as? ImportState.Running)?.message
        var deleting by remember { mutableStateOf<Article?>(null) }
        var voiceMenu by remember { mutableStateOf(false) }
        var sliderPreview by remember { mutableStateOf<Float?>(null) }
        var viewWindow by remember { mutableIntStateOf(0) }
        val article = lib.articles.firstOrNull { it.id == selected }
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
        /** Select an article and reset transient reader navigation state. */
        fun choose(a: Article) {
            selected = a.id
            viewWindow = 0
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
            if (shared != null) {
                if (shared.length > ReadingPlan.MAX_TEXT)
                    error = "Text exceeds the two-million-character limit"
                else if (shared.length > 50_000) {
                    largeText = shared
                    input = ""
                    addMode = "text"
                } else {
                    input = shared
                    largeText = null
                    addMode = if (shared.startsWith("https://")) "url" else "text"
                }
                consumed()
            }
        }
        LaunchedEffect(article?.id) {
            readerPlan = null
            sliderPreview = null
            viewWindow = 0
            if (article != null) {
                try {
                    val text = app.library.text(article.id)
                    val plan =
                        withContext(Dispatchers.Default) {
                            ReadingPlan.create(text, article.language)
                        }
                    readerPlan = plan
                    val index =
                        plan
                            .seek(article.progress)
                            .index
                            .coerceAtMost(plan.segments.lastIndex.coerceAtLeast(0))
                    viewWindow = index / 100 * 100
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: "Could not open article"
                }
            }
        }
        BackHandler(selected != null) { selected = null }
        val currentArticle = article
        Scaffold(
            topBar = {
                LorevelinHeader(
                    canAdd = !activeImport && !blockingExport,
                    onAdd = { addMode = "choose" },
                )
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
                                    "Open Android Settings > Apps > Lorevelin > Battery to review background restrictions."
                            }
                        },
                        onAdd = { addMode = "choose" },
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
                        readerText,
                        viewWindow,
                        isCurrent,
                        playback.index,
                        onWindow = { viewWindow = it },
                        onSeek = { index ->
                            readerPlan?.let { plan ->
                                command(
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
                                onClick = { selected = null },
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
                                if (isCurrent && sliderPreview == null) playback.index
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
                                        command(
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
                                    command(
                                        ReaderCommands.STEP,
                                        Bundle().apply { putInt("delta", -1) },
                                    )
                                },
                                onNext = {
                                    command(
                                        ReaderCommands.STEP,
                                        Bundle().apply { putInt("delta", 1) },
                                    )
                                },
                                onToggle = {
                                    if (isCurrent && playing) controller?.pause()
                                    else if (
                                        isCurrent &&
                                            !currentArticle.complete &&
                                            position < 1f &&
                                            !playback.message.startsWith("Playback error")
                                    )
                                        controller?.play()
                                    else
                                        command(
                                            ReaderCommands.OPEN,
                                            Bundle().apply {
                                                putString("id", currentArticle.id)
                                                putBoolean("play", true)
                                            },
                                        )
                                },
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
                                onMark = {
                                    command(
                                        ReaderCommands.MARK,
                                        Bundle().apply {
                                            putString("id", currentArticle.id)
                                            putBoolean("complete", !currentArticle.complete)
                                        },
                                    )
                                },
                                onDelete = { deleting = currentArticle },
                            )
                        },
                    )
                }
            }
        }
        addMode?.let { mode ->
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
                        mode == "text" && value.length > 50_000 -> {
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
                    bookPicker.launch(arrayOf("application/pdf", "application/epub+zip"))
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
                                        if (selected == a.id) selected = null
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
