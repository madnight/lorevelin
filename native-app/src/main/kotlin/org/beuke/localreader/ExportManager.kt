package org.beuke.localreader

import android.content.Context
import android.net.Uri
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Read-only export lifecycle states observed by the reader interface. */
sealed interface ExportState {
    data object Idle : ExportState

    data class Running(val title: String, val completed: Int, val total: Int) : ExportState

    data class Ready(val title: String, val file: File, val error: String? = null) : ExportState

    data class Failed(val message: String) : ExportState

    data class Saving(val title: String) : ExportState
}

/** Application-owned coordinator for durable background exports and user-selected output files. */
class ExportManager(private val context: Context, private val scope: CoroutineScope) {
    private val work = WorkManager.getInstance(context)
    private val mutable = MutableStateFlow<ExportState>(ExportState.Idle)
    val state = mutable.asStateFlow()
    private var saveJob: Job? = null
    private val observations = ExportObservationGate()

    init {
        scope.launch {
            work.getWorkInfosForUniqueWorkFlow(EXPORT_WORK).collect { list ->
                if (saveJob?.isCompleted == false) return@collect
                val observation = observations.capture()
                val previous = mutable.value
                val next = withContext(Dispatchers.IO) { resolveExportState(list, previous) }

                // Reject even an ABA change (e.g. Idle -> Running -> Saving -> Idle).
                if (observations.isCurrent(observation) && saveJob?.isCompleted != false)
                    mutable.compareAndSet(previous, next)
            }
        }
    }

    /** Resolve work status and inspect temporary files on the IO dispatcher. */
    private fun resolveExportState(list: List<WorkInfo>, previous: ExportState): ExportState {
        val info =
            list.firstOrNull { !it.state.isFinished }
                ?: list
                    .filter {
                        it.state == WorkInfo.State.SUCCEEDED && exportFile(context, it.id).isFile
                    }
                    .maxByOrNull { exportFile(context, it.id).lastModified() }
                ?: list.lastOrNull()
        if (info == null) return ExportState.Idle
        return when (info.state) {
            WorkInfo.State.RUNNING,
            WorkInfo.State.ENQUEUED,
            WorkInfo.State.BLOCKED ->
                ExportState.Running(
                    info.progress.getString("title")
                        ?: (previous as? ExportState.Running)?.title
                        ?: "Preparing audio",
                    info.progress.getInt("done", 0),
                    info.progress.getInt("total", 1),
                )
            WorkInfo.State.SUCCEEDED -> {
                val file = exportFile(context, info.id)
                if (file.isFile)
                    ExportState.Ready(info.outputData.getString("title") ?: "Article", file)
                else ExportState.Idle
            }
            WorkInfo.State.FAILED ->
                ExportState.Failed(info.outputData.getString("error") ?: "Audio export failed")
            WorkInfo.State.CANCELLED -> {
                exportFile(context, info.id).delete()
                File(exportDirectory(context), "${info.id}.json").delete()
                ExportState.Idle
            }
        }
    }

    /** Enqueue one persistent audio export for the selected article and voice. */
    fun start(article: Article) {
        if (saveJob?.isCompleted == false || !mutable.value.canStartExport()) return
        observations.invalidate()
        mutable.value = ExportState.Running(article.title, 0, 1)
        val model = SpeechModelPreferences.get(context)
        val config = ExportRenderConfig(
            Voice.resolve(article.voiceFor(model), article.language, model),
            PausePreferences.get(context), SegmentationPreferences.get(context),
        )
        val fields = config.fields() + mapOf("article" to article.id, "title" to article.title)
        val request =
            OneTimeWorkRequestBuilder<ExportWorker>()
                .setInputData(Data.Builder().putAll(fields).build())
                .build()
        work.enqueueUniqueWork(EXPORT_WORK, ExistingWorkPolicy.KEEP, request)
    }

    /** Stream a completed WAV into the chosen document URI, retaining it on save failure. */
    fun save(uri: Uri) {
        val ready = mutable.value as? ExportState.Ready ?: return
        if (saveJob?.isCompleted == false) return
        observations.invalidate()
        mutable.value = ExportState.Saving(ready.title)
        saveJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    saveCompletedExport(ready, Dispatchers.IO, { copyExport(ready.file, uri) }) {
                        mutable.value = it
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mutable.value =
                        ready.copy(error = e.message ?: "Save failed; try another destination")
                }
            }
    }

    /** Copy one bounded buffer at a time; the caller owns the source file and IO dispatcher. */
    private suspend fun copyExport(file: File, uri: Uri) {
        val dest = context.contentResolver.openOutputStream(uri, "w")
            ?: throw IOException("Cannot open selected destination")
        dest.use { stream ->
            file.inputStream().use { input ->
                val buffer = ByteArray(FILE_BUFFER_BYTES)
                val coroutine = currentCoroutineContext()
                var count = input.read(buffer)
                while (count >= 0) {
                    coroutine.ensureActive()
                    stream.write(buffer, 0, count)
                    count = input.read(buffer)
                }
                coroutine.ensureActive()
            }
        }
    }

    /** Cancel an active export or discard its completed temporary file. */
    fun cancel() {
        when (val old = mutable.value) {
            is ExportState.Ready -> {
                observations.invalidate()
                old.file.delete()
                mutable.value = ExportState.Idle
            }
            is ExportState.Failed -> {
                observations.invalidate()
                work.pruneWork()
                mutable.value = ExportState.Idle
            }
            is ExportState.Running -> work.cancelUniqueWork(EXPORT_WORK)
            is ExportState.Saving -> saveJob?.cancel()
            ExportState.Idle -> Unit
        }
    }
}

/** Beginning an export is legal only when there is no running job or pending output. */
internal fun ExportState.canStartExport(): Boolean = when (this) {
    ExportState.Idle, is ExportState.Failed -> true
    else -> false
}

/** Main-thread epoch prevents an older IO observation from re-publishing a consumed WAV. */
internal class ExportObservationGate {
    private var epoch = 0L
    fun capture(): Long = epoch
    fun invalidate() { epoch++ }
    fun isCurrent(observation: Long): Boolean = observation == epoch
}

/**
 * Transfer a completed export and consume its temporary file only after the destination is closed.
 * A cancellation during the dispatcher return must not publish a Ready state for a deleted file.
 * The caller still owns reporting ordinary I/O failures.
 */
internal suspend fun saveCompletedExport(
    ready: ExportState.Ready,
    io: CoroutineDispatcher,
    copy: suspend () -> Unit,
    publish: (ExportState) -> Unit,
) {
    var consumed = false
    try {
        withContext(io) {
            copy()
            ensureActive()
            if (!ready.file.delete())
                throw IOException("Audio was saved, but temporary storage could not be cleared")
            consumed = true
        }
        publish(ExportState.Idle)
    } catch (e: CancellationException) {
        publish(if (consumed) ExportState.Idle else ready)
        throw e
    }
}
