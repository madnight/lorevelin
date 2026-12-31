package org.beuke.localreader

import android.app.Application
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Immutable observed playback state shared between service and reader UI. */
data class PlaybackSnapshot(
    val articleId: String? = null,
    val index: Int = 0,
    val progress: Double = 0.0,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val message: String = "Ready",
)

/** Composition root for long-lived native services and observable application state. */
class LorevelinApp : Application() {
    private companion object { const val OLD_PLAN_AGE_MS = 24 * 60 * 60 * 1000L }

    private val transcription = AtomicBoolean(false)
    val isTranscribing get() = transcription.get()

    /** Prevent overlapping native recognition sessions across activity recreation. */
    internal fun beginTranscription() = transcription.compareAndSet(false, true)
    internal fun endTranscription() { transcription.set(false) }

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val clips by lazy { ResumeClipStore(this) }
    val library by lazy { LibraryStore(this, resumeClips = clips) }
    val synthesis by lazy { NanoEngine(this) }
    val imports by lazy { ImportManager(this, library, applicationScope) }
    val export by lazy { ExportManager(this, applicationScope) }
    private val playbackMutable = MutableStateFlow(PlaybackSnapshot())
    val playback = playbackMutable.asStateFlow()
    private val preferencesMutable = MutableStateFlow(PlaybackPreferences())
    val playbackPreferences = preferencesMutable.asStateFlow()

    /** Publish the playback service's rate and current sleep countdown. */
    internal fun updatePlaybackPreferences(value: PlaybackPreferences) {
        preferencesMutable.value = value
    }

    /** Publish the latest immutable playback snapshot for UI observers. */
    internal fun updatePlayback(value: PlaybackSnapshot) {
        playbackMutable.value = value
    }

    private val errorMutable = MutableStateFlow<String?>(null)
    val startupError = errorMutable.asStateFlow()
    private var initialization: Job? = null

    /** Initialize application-scoped services and open the local library. */
    override fun onCreate() {
        super.onCreate()
        applicationScope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - OLD_PLAN_AGE_MS
            cacheDir.listFiles()?.filter {
                val abandonedPlan = it.name.startsWith("reading-plan-") && it.name.endsWith(".segments")
                val abandonedBook = (it.name.startsWith("book-body-") && it.name.endsWith(".part")) ||
                    (it.name.startsWith("book-") && it.name.endsWith(".import"))
                (abandonedPlan || abandonedBook) && it.lastModified() < cutoff
            }?.forEach { it.delete() }
        }
        openLibrary()
    }

    /** Start or retry initialization without overlapping another startup job. */
    fun openLibrary() {
        if (initialization?.isActive == true) return
        errorMutable.value = null
        initialization =
            applicationScope.launch {
                try {
                    library.initialize()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errorMutable.value = e.message ?: "Could not open library"
                }
            }
    }
}

internal val Context.graph
    get() = applicationContext as LorevelinApp
