package org.beuke.localreader

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Last service observation for the UI. Durable progress belongs to [LibraryStore], not this snapshot. */
data class PlaybackSnapshot(
    val articleId:String? = null,
    val index:Int = 0,
    val progress:Double=0.0,
    val playing:Boolean=false,
    val loading:Boolean=false,
    val message:String="Ready"
)

/** Composition root for process-owned services. Never give these collaborators an Activity context. */
class LorevelinApp : Application() {
    val applicationScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    val clips by lazy { ResumeClipStore(this) }
    val library by lazy { LibraryStore(this,resumeClips=clips) }
    val synthesis by lazy { NanoEngine(this) }
    val imports by lazy { ImportManager(this,library,applicationScope) }
    val export by lazy { ExportManager(this,applicationScope) }
    private val playbackMutable=MutableStateFlow(PlaybackSnapshot())
    val playback=playbackMutable.asStateFlow()
    internal fun updatePlayback(value:PlaybackSnapshot){playbackMutable.value=value}
    private val errorMutable=MutableStateFlow<String?>(null)
    val startupError=errorMutable.asStateFlow()
    private var initialization:Job?=null
    override fun onCreate() {
        super.onCreate()
        openLibrary()
    }
    fun openLibrary() {
        if(initialization?.isActive==true)return
        errorMutable.value=null
        initialization=applicationScope.launch {
            try { library.initialize() }
            catch(e:Exception) { if(e is kotlinx.coroutines.CancellationException)throw e;errorMutable.value = e.message ?: "Could not open library" }
        }
    }
}
internal val Context.graph get()=applicationContext as LorevelinApp
