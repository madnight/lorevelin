package org.beuke.localreader

import android.content.Context
import android.net.Uri
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Export presentation state. Ready owns a private WAV that can still be saved after a destination error. */
sealed interface ExportState {
    data object Idle:ExportState
    data class Running(val title:String,val completed:Int,val total:Int):ExportState
    data class Ready(val title:String,val file:File,val error:String?=null):ExportState
    data class Failed(val message:String):ExportState
    data class Saving(val title:String):ExportState
}

/** Main-thread facade over durable unique work and a separate process-local copy to a user-selected URI. */
class ExportManager(private val context:Context,private val scope:CoroutineScope) {
    private val work=WorkManager.getInstance(context)
    private val mutable=MutableStateFlow<ExportState>(ExportState.Idle)
    val state=mutable.asStateFlow()
    private var saveJob:Job?=null
    init {
        scope.launch {
            work.getWorkInfosForUniqueWorkFlow(EXPORT_WORK).collect { list ->
                if(saveJob?.isActive==true)return@collect
                val previous=mutable.value
                val next=withContext(Dispatchers.IO) {
                    val info=list.firstOrNull { !it.state.isFinished } ?: list.filter { it.state==WorkInfo.State.SUCCEEDED && exportFile(context,it.id).isFile }.maxByOrNull { exportFile(context,it.id).lastModified() } ?: list.lastOrNull()
                    if(info==null)return@withContext ExportState.Idle
                    when(info.state) {
                        WorkInfo.State.RUNNING,WorkInfo.State.ENQUEUED,WorkInfo.State.BLOCKED -> ExportState.Running(
                            info.progress.getString("title") ?: (previous as? ExportState.Running)?.title ?: "Preparing audio",
                            info.progress.getInt("done",0),info.progress.getInt("total",1))
                        WorkInfo.State.SUCCEEDED -> {
                            val file=exportFile(context,info.id)
                            if(file.isFile) ExportState.Ready(info.outputData.getString("title") ?: "Article",file)
                            else ExportState.Idle
                        }
                        WorkInfo.State.FAILED -> ExportState.Failed(info.outputData.getString("error") ?: "Audio export failed")
                        WorkInfo.State.CANCELLED -> {
                            exportFile(context,info.id).delete()
                            File(exportDirectory(context),"${info.id}.json").delete()
                            ExportState.Idle
                        }
                    }
                }
                // A save, discard or new request may have started during disk IO.
                mutable.compareAndSet(previous,next)
            }
        }
    }
    fun start(article:Article) {
        if(mutable.value is ExportState.Running || mutable.value is ExportState.Ready || mutable.value is ExportState.Saving)return
        mutable.value=ExportState.Running(article.title,0,1)
        val request=OneTimeWorkRequestBuilder<ExportWorker>().setInputData(workDataOf(
            "article" to article.id,"title" to article.title,"voice" to article.voice)).build()
        work.enqueueUniqueWork(EXPORT_WORK,ExistingWorkPolicy.KEEP,request)
    }
    /** Copies a ready file on IO. A failed copy retains the source for retry; the destination may be partial. */
    fun save(uri:Uri) {
        val ready=mutable.value as? ExportState.Ready ?: return
        if(saveJob?.isActive==true)return
        mutable.value=ExportState.Saving(ready.title)
        saveJob=scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val dest=context.contentResolver.openOutputStream(uri,"w") ?: throw IOException("Cannot open selected destination")
                    dest.use { stream ->
                        ready.file.inputStream().use { input ->
                            val buf=ByteArray(65536)
                            while(true) {
                                ensureActive()
                                val n=input.read(buf);if(n<0)break
                                stream.write(buf,0,n)
                            }
                        }
                    }
                    if(!ready.file.delete()) throw IOException("Audio was saved, but temporary storage could not be cleared")
                }
                mutable.value=ExportState.Idle
            }catch(e:CancellationException){mutable.value=ready;throw e}
            catch(e:Exception){mutable.value=ready.copy(error=e.message ?: "Save failed; try another destination")}
        }
    }
    fun cancel(){
        when(val old=mutable.value) {
            is ExportState.Ready -> {old.file.delete();mutable.value=ExportState.Idle}
            is ExportState.Failed -> {work.pruneWork();mutable.value=ExportState.Idle}
            is ExportState.Running -> work.cancelUniqueWork(EXPORT_WORK)
            is ExportState.Saving -> saveJob?.cancel()
            ExportState.Idle -> Unit
        }
    }
}
