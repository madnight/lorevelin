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
    val segmentation: ReaderSegmentation = ReaderSegmentation.ICU,
    val generation: Long = 0L,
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
    private val synthesisDelegate = lazy { NanoEngine(this) }
    val synthesis by synthesisDelegate
    internal val voicePreviewAudio by lazy { VoicePreviewAudio(this) }
    val imports by lazy { ImportManager(this, library, applicationScope) }
    private val exportDelegate = lazy { ExportManager(this, applicationScope) }
    val export by exportDelegate
    private val playbackMutable = MutableStateFlow(PlaybackSnapshot())
    val playback = playbackMutable.asStateFlow()
    private val preferencesMutable = MutableStateFlow(PlaybackPreferences())
    val playbackPreferences = preferencesMutable.asStateFlow()
    private val segmentationMutable by lazy { MutableStateFlow(SegmentationPreferences.get(this)) }
    val readerSegmentation by lazy { segmentationMutable.asStateFlow() }

    /** New reader sessions adopt this setting; an already playing plan remains stable. */
    internal fun setReaderSegmentation(mode: ReaderSegmentation) {
        SegmentationPreferences.set(this, mode)
        segmentationMutable.value = mode
    }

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
            // 0.0.16 staged both TTS models under revision-scoped cache names.
            // These are regenerable assets, not the library, resume clip or exported audio.
            listOf(
                "speech-model-mini-8e89ae2a718ee4bb893c67d67657e520e6112faf",
                "speech-model-nano-0843ae614780b04e4260c91b601e374c4b81250d",
            ).forEach { java.io.File(cacheDir, it).deleteRecursively() }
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

    /**
     * React only to actual memory-pressure callbacks, not routine UI hiding or an arbitrary idle
     * timer. Android may omit these legacy callbacks on newer releases; no timer is substituted.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) reclaimIdleVoice()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        reclaimIdleVoice()
    }

    /** Playback/export can be active even in a gap between native calls. Keep that session warm. */
    private fun reclaimIdleVoice() {
        if (!synthesisDelegate.isInitialized()) return
        synthesis.releaseSentenceMemory()
        val playing = playback.value
        val exporting = exportDelegate.isInitialized() &&
            export.state.value.let { it is ExportState.Running || it is ExportState.Saving }
        if (playing.playing || playing.loading || exporting) return
        applicationScope.launch {
            try {
                synthesis.releaseIdleModel()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("LorevelinMemory", "Could not release idle voice cache", e)
            }
        }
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
