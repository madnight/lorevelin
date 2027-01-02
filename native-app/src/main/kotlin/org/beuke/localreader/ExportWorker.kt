package org.beuke.localreader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val EXPORT_WORK = "lorevelin-audio-export"
private const val EXPORT_PLAN_VERSION = 2
private const val NOTIFICATION_ID = 713
private const val NOTIFICATION_INTERVAL_SEGMENTS = 5
private const val MAX_ERROR_LENGTH = 1000

/** Reject interrupted 0.0.16 Mini jobs rather than silently produce a different voice. */
internal fun requireSupportedExport(model: String?, voice: String?) {
    require(model != "mini" && voice?.startsWith("mini:") != true) {
        "Kitten Mini was removed. Start a new export using Nano."
    }
}

/** Resolve the private directory that holds resumable audio exports. */
internal fun exportDirectory(context: Context) =
    File(context.filesDir, "exports-v2").apply { mkdirs() }

/** Resolve the temporary WAV for a specific WorkManager request. */
internal fun exportFile(context: Context, id: UUID) = File(exportDirectory(context), "$id.wav")

/**
 * The committed PCM offset is advanced only after a complete, synced segment. WorkManager can start
 * this worker again after Android terminates its process, so a restart truncates any uncommitted
 * partial tail rather than repeating audio.
 */
class ExportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = applicationContext
    private val checkpoint = AtomicFile(File(exportDirectory(app), "$id.json"))
    private val file = exportFile(app, id)

    /** Build a private foreground notification with progress and a cancel action. */
    private fun notification(title: String, done: Int, total: Int): Notification {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                "lorevelin-exports",
                "Audio export",
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        return NotificationCompat.Builder(app, "lorevelin-exports")
            .setContentTitle("Lorevelin audio export")
            .setContentText(title)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(total.coerceAtLeast(1), done, total == 0)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                WorkManager.getInstance(app).createCancelPendingIntent(id),
            )
            .build()
    }

    /** Choose the foreground-service type appropriate to the Android API level. */
    private fun foreground(title: String, done: Int, total: Int): ForegroundInfo {
        val n = notification(title, done, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    /** Atomically record the next segment and synced PCM offset for crash recovery. */
    private fun persist(index: Int, bytes: Long) {
        val saved = JSONObject().put("version", EXPORT_PLAN_VERSION).put("next", index).put("bytes", bytes)
        checkpoint.writeAtomically { it.write(saved.toString().toByteArray()) }
    }

    private fun readCheckpoint(): JSONObject? {
        if (!checkpoint.baseFile.isFile && !File(checkpoint.baseFile.path + ".bak").isFile) return null
        return JSONObject(checkpoint.readFully().toString(Charsets.UTF_8))
            .takeIf { it.optInt("version") == EXPORT_PLAN_VERSION }
    }

    /**
     * Resume or generate a WAV incrementally, checkpointing each committed segment and preserving
     * retry state on interruption.
     */
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val articleId = inputData.getString("article") ?: return@withContext Result.failure()
            val title = inputData.getString("title").orEmpty().take(MAX_TITLE_LENGTH)
            try {
                requireSupportedExport(inputData.getString("model"), inputData.getString("voice"))
                setForeground(foreground(title, 0, 0))
                val store = app.graph.library
                store.initialize()
                val article =
                    store.state.value.articles.firstOrNull { it.id == articleId }
                        ?: throw IOException("Export article was deleted")
                val mode = ReaderSegmentation.decode(inputData.getString("segmentation"))
                documentPlan(store, article, app.cacheDir, mode).use { plan ->
                    val voice = Voice.resolve(inputData.getString("voice"), article.language)
                    val pacing = PausePacing.decode(inputData.getString("pacing"))
                    val saved = readCheckpoint()
                    val start = saved?.getInt("next") ?: 0
                    val bytes = saved?.getLong("bytes") ?: 0
                    require(start in 0..plan.segments.size && bytes >= 0)
                    val total = plan.segments.size
                    WavWriter(file, resumeBytes = bytes).use { writer ->
                        for (index in start until total) {
                            ensureActive()
                            renderReaderAudio(app.graph.synthesis, plan, index, voice, writer, pacing)
                            val written = writer.checkpointBytes()
                            persist(index + 1, written)
                            setProgress(
                                workDataOf("title" to title, "done" to index + 1, "total" to total)
                            )
                            if (index % NOTIFICATION_INTERVAL_SEGMENTS == 0 || index + 1 == total)
                                setForeground(foreground(title, index + 1, total))
                        }
                    }
                }
                checkpoint.delete()
                Result.success(workDataOf("title" to title))
            } catch (e: CancellationException) {
                // Android may reschedule this same work. Preserve synced checkpoint and partial
                // WAV.
                throw e
            } catch (e: Exception) {
                file.delete()
                checkpoint.delete()
                Result.failure(
                    workDataOf("error" to (e.message ?: "Audio export failed").take(MAX_ERROR_LENGTH))
                )
            }
        }
}
