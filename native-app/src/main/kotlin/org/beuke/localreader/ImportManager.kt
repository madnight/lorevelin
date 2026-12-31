package org.beuke.localreader

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Read-only import lifecycle states including terminal success and failure. */
sealed interface ImportState {
    data object Idle : ImportState

    data class Running(val message: String) : ImportState

    data class Done(val articleId: String) : ImportState

    data class Failed(val message: String) : ImportState
}

/** Application-owned importer that serializes document ingestion. */
class ImportManager(
    private val context: Context,
    private val store: LibraryStore,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow<ImportState>(ImportState.Idle)
    val state = current.asStateFlow()
    private var job: Job? = null

    /** Run a single import job and retain ownership until cancellation cleanup completes. */
    private fun start(message: String, task: suspend () -> ImportedArticle) {
        // Cancellation can leave a parser or storage write unwinding on IO.
        if (job?.isCompleted == false) return
        job =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                current.value = ImportState.Running(message)
                try {
                    val imported = task()
                    val article = try {
                        store.add(imported)
                    } finally {
                        imported.stagedBody?.delete()
                    }
                    current.value = ImportState.Done(article.id)
                } catch (e: CancellationException) {
                    current.value = ImportState.Idle
                    throw e
                } catch (e: Exception) {
                    current.value = ImportState.Failed(e.message ?: "Import failed")
                }
            }
    }

    /** Add pasted prose through the same asynchronous import pipeline. */
    fun text(data: ImportedArticle) = start("Saving article") { data }

    /** Fetch and import an HTTPS article. */
    fun url(url: String) = start("Fetching article") { ArticleImporter.fetch(url) }

    /** Import a local PDF or EPUB and publish page or section progress. */
    fun book(uri: Uri, mimeHint: String? = null) =
        start("Importing local document") {
            BookImporter(context).import(uri, mimeHint) { index, total ->
                current.value = ImportState.Running("Reading page or section $index / $total")
            }
        }

    /** Request cancellation without admitting a second job before cleanup. */
    fun cancel() {
        job?.cancel()
    }

    /** Clear a terminal import state after the UI consumes it. */
    fun acknowledge() {
        if (current.value !is ImportState.Running) current.value = ImportState.Idle
    }
}
