package org.beuke.localreader

import android.content.Context
import android.net.Uri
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

sealed interface ExportState {
    data object Idle:ExportState
    data class Running(val title:String,val completed:Int,val total:Int):ExportState
    data class Ready(val title:String,val file:File,val error:String?=null):ExportState
    data class Failed(val message:String):ExportState
    data class Saving(val title:String):ExportState
}

class ExportManager(
    private val context:Context,
    private val store:LibraryStore,
    private val speech:SpeechSynthesizer,
    private val scope:CoroutineScope
) {
    private val mutable=MutableStateFlow<ExportState>(ExportState.Idle)
    val state=mutable.asStateFlow()
    private var job:Job?=null
    private var output:File?=null
    init { File(context.cacheDir,"export-v1").listFiles()?.filter { it.isFile }?.forEach { it.delete() } }
    fun start(article:Article) {
        if(job?.isActive==true)return
        output?.delete();output=null
        mutable.value=ExportState.Running(article.title,0,1)
        job=scope.launch {
            var file:File?=null
            try {
                withContext(Dispatchers.IO) {
                    val plan=ReadingPlan.create(store.text(article.id),article.language)
                    val voice=Voice.resolve(article.voice,article.language)
                    val dir=File(context.cacheDir,"export-v1").apply { mkdirs() }
                    file=File.createTempFile("audio-",".wav",dir)
                    val target=checkNotNull(file)
                    WavWriter(target).use { writer ->
                        for((i,segment) in plan.segments.withIndex()) {
                            ensureActive()
                            speech.synthesize(segment.text,voice,writer)
                            mutable.value=ExportState.Running(article.title,i+1,plan.segments.size)
                        }
                    }
                }
                output=checkNotNull(file);mutable.value=ExportState.Ready(article.title,checkNotNull(file))
            } catch(e:CancellationException) {
                file?.delete();mutable.value=ExportState.Idle;throw e
            } catch(e:Exception) {
                file?.delete();mutable.value=ExportState.Failed(e.message ?: "Audio export failed")
            }
        }
    }
    fun save(uri:Uri) {
        val ready=mutable.value as? ExportState.Ready ?: return
        if(job?.isActive==true)return
        mutable.value=ExportState.Saving(ready.title)
        job=scope.launch {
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
                }
                ready.file.delete();output=null;mutable.value=ExportState.Idle
            }catch(e:CancellationException){mutable.value=ready;throw e}
            catch(e:Exception){mutable.value=ready.copy(error=e.message ?: "Save failed; try another destination")}
        }
    }
    fun cancel(){job?.cancel();if(mutable.value is ExportState.Ready||mutable.value is ExportState.Failed){output?.delete();output=null;mutable.value=ExportState.Idle}}
}
