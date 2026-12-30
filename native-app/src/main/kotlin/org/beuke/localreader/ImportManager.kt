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

/** UI-visible progress of one process-local import. Done carries the committed ID, not a second copy of the text. */
sealed interface ImportState {
    data object Idle:ImportState
    data class Running(val message:String):ImportState
    data class Done(val articleId:String):ImportState
    data class Failed(val message:String):ImportState
}
/** Main-thread coordinator. The application scope lets imports survive Activity recreation but not process death. */
class ImportManager(private val context:Context,private val store:LibraryStore,private val scope:CoroutineScope) {
    private val current=MutableStateFlow<ImportState>(ImportState.Idle)
    val state=current.asStateFlow()
    private var job:Job?=null
    private fun start(message:String,task:suspend ()->ImportedArticle) {
        // Cancellation can leave a parser or storage write unwinding on IO.
        if(job?.isCompleted==false)return
        job=scope.launch(start=CoroutineStart.UNDISPATCHED) {
            current.value=ImportState.Running(message)
            try {
                val article=store.add(task())
                current.value=ImportState.Done(article.id)
            }catch(e:CancellationException){current.value=ImportState.Idle;throw e}
            catch(e:Exception){current.value=ImportState.Failed(e.message?:"Import failed")}
        }
    }
    fun text(data:ImportedArticle)=start("Saving article"){data}
    fun url(url:String)=start("Fetching article"){ArticleImporter.fetch(url)}
    fun book(uri:Uri)=start("Importing local document"){
        BookImporter(context).import(uri){index,total->current.value=ImportState.Running("Reading page or section $index / $total")}
    }
    /** Requests cancellation; the slot remains occupied until parsing or storage cleanup has unwound. */
    fun cancel(){job?.cancel()}
    fun acknowledge(){if(current.value !is ImportState.Running)current.value=ImportState.Idle}
}
