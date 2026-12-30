package org.beuke.localreader

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** In-app Media3 command vocabulary. External trusted media controllers receive transport controls only. */
internal object ReaderCommands {
    val OPEN=SessionCommand("org.beuke.localreader.OPEN",Bundle.EMPTY)
    val SEEK=SessionCommand("org.beuke.localreader.SEEK",Bundle.EMPTY)
    val VOICE=SessionCommand("org.beuke.localreader.VOICE",Bundle.EMPTY)
    val MARK=SessionCommand("org.beuke.localreader.MARK",Bundle.EMPTY)
    val CLOSE=SessionCommand("org.beuke.localreader.CLOSE",Bundle.EMPTY)
    val STEP=SessionCommand("org.beuke.localreader.STEP",Bundle.EMPTY)
    val ALL=listOf(OPEN,SEEK,VOICE,MARK,CLOSE,STEP)
}

/** Owns the player, its bounded lookahead queue and the current generation of synthesized files. */
@UnstableApi
class ReadingService : MediaSessionService() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val commands=Mutex()
    private val checkpoints=Mutex()
    private lateinit var player:ExoPlayer
    private var session:MediaSession?=null
    private data class Chunk(val index:Int,val file:File,val durationMs:Long)
    private data class Active(val article:Article,val plan:ReadingPlan,val voice:Voice,val generation:Long,var next:Int,val files:MutableMap<String,Chunk> = linkedMapOf())
    private var active:Active?=null
    private var generation=0L
    private var fillJob:Job?=null
    private var changing=false
    private var snapshot=PlaybackSnapshot()
    private var ticks=0
    private var userWantsPlayback=false
    private var playbackError:String?=null
    private val audioDir by lazy { File(cacheDir,"reader-playback-v1").apply { mkdirs() } }
    override fun onCreate() {
        super.onCreate()
        // Previous process's session chunks are not reusable; persisted checkpoints are.
        audioDir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        player=ExoPlayer.Builder(this).setAudioAttributes(AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_LOCAL).build()
        player.addListener(object:Player.Listener {
            override fun onMediaItemTransition(mediaItem:MediaItem?,reason:Int) {
                if(changing)return
                if(mediaItem!=null) {
                    publish()
                    scope.launch { save(); trimPast() }
                    scheduleFill()
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                if(changing)return
                userWantsPlayback=playWhenReady
                publish()
                if(!playWhenReady)scope.launch { save() } else scheduleFill()
            }
            override fun onIsPlayingChanged(isPlaying:Boolean){
                if(!changing) {
                    publish()
                    if(isPlaying && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                        android.util.Log.i("LorevelinKotlinTest","PLAYING progress=${snapshot.progress}")
                }
            }
            override fun onPlaybackStateChanged(playbackState:Int) {
                if(changing)return
                publish()
                if(playbackState==Player.STATE_ENDED) {
                    val a=active ?: return
                    val c=player.currentMediaItem?.mediaId?.let(a.files::get)
                    if(c!=null && c.index==a.plan.segments.lastIndex) {
                        userWantsPlayback=false
                        scope.launch { save() }
                    } else scheduleFill()
                }
            }
            override fun onPlayerError(error:PlaybackException) { fail(error.message ?: "Playback failed") }
        })
        val intent=PendingIntent.getActivity(this,0,Intent(this,ReaderActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session=MediaSession.Builder(this,player).setSessionActivity(intent).setCallback(callback).build()
        scope.launch {
            while(true) {
                delay(1000)
                if(!changing && active!=null) {
                    publish()
                    if(++ticks>=5){save();ticks=0}
                }
            }
        }
    }
    private fun publish(message:String?=null,loading:Boolean?=null) {
        val a=active ?: return
        val current=player.currentMediaItem?.mediaId?.let(a.files::get)
        val fraction=if(current!=null && current.durationMs>0) (player.currentPosition.toDouble()/current.durationMs).coerceIn(0.0,1.0) else 0.0
        val index=current?.index ?: snapshot.index
        val completed=player.playbackState==Player.STATE_ENDED && current?.index==a.plan.segments.lastIndex
        val p=when {
            completed -> 1.0
            current!=null -> a.plan.progress(Position(index,fraction))
            else -> snapshot.progress
        }
        val status=message ?: playbackError ?: when {
            player.playbackState==Player.STATE_BUFFERING -> "Buffering offline audio…"
            player.isPlaying -> "Playing offline"
            completed -> "Completed"
            loading==true -> "Preparing offline audio…"
            else -> "Paused"
        }
        snapshot=PlaybackSnapshot(a.article.id,index,p,player.isPlaying,loading ?: (player.playbackState==Player.STATE_BUFFERING),status)
        graph.updatePlayback(snapshot)
    }
    private suspend fun save() = checkpoints.withLock {
        val a=active ?: return@withLock
        publish()
        val p=snapshot.progress
        try { graph.library.checkpoint(a.article.id,p,p>=1.0,a.voice.id) }
        catch(e:CancellationException){throw e}
        catch(e:Exception){graph.updatePlayback(snapshot.copy(message="Progress could not be saved: ${e.message}"))}
        val current=player.currentMediaItem?.mediaId?.let(a.files::get)
        if(current!=null)pinClip(a,current.index,current.file,current.durationMs)
    }
    private suspend fun pinClip(a:Active,index:Int,file:File,duration:Long) {
        try {
            withContext(Dispatchers.IO) { graph.clips.pin(a.article.id,a.voice,index,a.plan.segments[index].text,file,duration) }
        } catch(e:CancellationException){throw e}
        catch(e:Exception){android.util.Log.w("LorevelinResume","Resume audio cache unavailable; position remains saved",e)}
    }

    private fun trimPast() {
        // Run only on main. Keep current and future segments, remove old files after removal from player.
        val past=player.currentMediaItemIndex
        if(past>0 && past<player.mediaItemCount) {
            val a=active ?: return
            val old=(0 until past).map{player.getMediaItemAt(it).mediaId}
            player.removeMediaItems(0,past)
            old.forEach { id->a.files.remove(id)?.file?.delete() }
        }
    }
    private suspend fun generate(a:Active,index:Int,resume:Boolean=false):Pair<MediaItem,Chunk> {
        val file=File.createTempFile("g${a.generation}-s${index}-",".wav",audioDir)
        try {
            val duration=withContext(Dispatchers.IO) {
                val cached=if(resume)graph.clips.restore(a.article.id,a.voice,index,a.plan.segments[index].text,file)else null
                if(cached!=null)cached else WavWriter(file,24_000L*2*180).use { writer ->
                    graph.synthesis.synthesize(a.plan.segments[index].text,a.voice,writer)
                    writer.durationMs.also { require(it>0) { "Empty synthesized audio" } }
                }
            }
            val chunk=Chunk(index,file,duration)
            val item=MediaItem.Builder().setMediaId("${a.generation}:$index").setUri(file.toURI().toString())
                .setMediaMetadata(MediaMetadata.Builder().setTitle(a.article.title).setAlbumTitle("Lorevelin").build()).build()
            return item to chunk
        } catch(e:Exception){file.delete();throw e}
    }
    /** Save before replacing a session, then join the producer before deleting files it could still reference. */
    private suspend fun reset() {
        changing=true
        try {
            if(active!=null)save()
            player.pause()
            fillJob?.cancelAndJoin()
            fillJob=null
            player.clearMediaItems()
            active?.files?.values?.forEach { it.file.delete() }
            active=null;generation++;playbackError=null
            snapshot=PlaybackSnapshot();graph.updatePlayback(snapshot)
            userWantsPlayback=false
        } finally { changing=false }
    }
    private suspend fun prepare(id:String,override:Double?=null,voiceOverride:String?=null):MediaSession.MediaItemsWithStartPosition {
        check(graph.export.state.value !is ExportState.Running && graph.export.state.value !is ExportState.Saving) { "Finish or cancel audio export first" }
        check(graph.imports.state.value !is ImportState.Running) { "Finish or cancel document import first" }
        graph.library.initialize()
        reset()
        val article=graph.library.state.value.articles.firstOrNull { it.id==id } ?: error("Article not found")
        val plan=withContext(Dispatchers.Default){ReadingPlan.create(graph.library.text(id),article.language)}
        require(plan.segments.isNotEmpty())
        val voice=Voice.resolve(voiceOverride ?: article.voice,article.language)
        val p=if(override!=null)override else if(article.complete)0.0 else article.progress
        val seek=plan.seek(p.coerceIn(0.0,0.999999999))
        val a=Active(article,plan,voice,++generation,seek.index+1)
        active=a;snapshot=PlaybackSnapshot(id,seek.index,plan.progress(seek),false,true,"Preparing offline voice…")
        graph.updatePlayback(snapshot)
        graph.library.checkpoint(id,snapshot.progress,false,voice.id)
        val clock=android.os.SystemClock.elapsedRealtime()
        val (item,chunk)=generate(a,seek.index,resume=true)
        android.util.Log.i("LorevelinKotlinTest","Resume clip ready in ${android.os.SystemClock.elapsedRealtime()-clock} ms")
        pinClip(a,seek.index,chunk.file,chunk.durationMs)
        check(active===a) { "Playback request was replaced" }
        a.files[item.mediaId]=chunk
        return MediaSession.MediaItemsWithStartPosition(listOf(item),0,(chunk.durationMs*seek.fraction).toLong())
    }
    /** At most one fill job per session. A chunk produced for a superseded generation must never enter the playlist. */
    private fun scheduleFill() {
        val a=active ?: return
        if(changing || playbackError!=null || fillJob?.isActive==true || a.next>=a.plan.segments.size || player.mediaItemCount==0)return
        fillJob=scope.launch {
            try {
                while(active===a && a.next<a.plan.segments.size && player.mediaItemCount-player.currentMediaItemIndex<3) {
                    ensureActive()
                    val index=a.next
                    val (item,chunk)=generate(a,index)
                    if(active!==a){chunk.file.delete();return@launch}
                    a.files[item.mediaId]=chunk;a.next++
                    val ended=player.playbackState==Player.STATE_ENDED
                    player.addMediaItem(item)
                    if(ended) {
                        player.seekToDefaultPosition(player.mediaItemCount-1)
                        player.prepare()
                        if(userWantsPlayback)player.play()
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){fail(e.message ?: "Could not synthesize next segment")}
        }
    }
    private fun fail(message:String) {
        playbackError="Playback error: $message"
        userWantsPlayback=false
        player.pause()
        publish(loading=false)
        scope.launch { save() }
    }
    private val callback=object:MediaSession.Callback {
        override fun onConnect(session:MediaSession,controller:MediaSession.ControllerInfo):MediaSession.ConnectionResult {
            if(controller.packageName!=packageName && !controller.isTrusted)return MediaSession.ConnectionResult.reject()
            val playerCommands=MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .remove(Player.COMMAND_SET_MEDIA_ITEM)
                .build()
            val builder=MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailablePlayerCommands(playerCommands)
            if(controller.packageName==packageName) {
                val available=MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                ReaderCommands.ALL.forEach { available.add(it) }
                builder.setAvailableSessionCommands(available.build())
            }
            return builder.build()
        }
        override fun onCustomCommand(session:MediaSession,controller:MediaSession.ControllerInfo,customCommand:SessionCommand,args:Bundle):ListenableFuture<SessionResult> {
            if(controller.packageName!=packageName)return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            val response=SettableFuture.create<SessionResult>()
            scope.launch {
                try {
                    commands.withLock {
                        val wasPlaying=player.playWhenReady
                        when(customCommand.customAction) {
                            ReaderCommands.CLOSE.customAction -> reset()
                            ReaderCommands.MARK.customAction -> {
                                val id=checkNotNull(args.getString("id"))
                                if(active?.article?.id==id) {
                                    reset()
                                }
                                val done=args.getBoolean("complete")
                                graph.library.checkpoint(id,if(done)1.0 else 0.0,done,activate=false)
                                withContext(Dispatchers.IO){graph.clips.clearIf(id)}
                            }
                            else -> {
                                val id=args.getString("id") ?: active?.article?.id ?: error("No article selected")
                                val seek=if(args.containsKey("progress"))args.getDouble("progress") else if(customCommand==ReaderCommands.VOICE)snapshot.progress
                                    else if(customCommand==ReaderCommands.STEP) active?.let { a -> a.plan.progress(Position((snapshot.index+args.getInt("delta")).coerceIn(0,a.plan.segments.lastIndex),0.0)) }
                                    else null
                                val voice=args.getString("voice")
                                val playlist=prepare(id,seek,voice)
                                changing=true
                                try { player.setMediaItems(playlist.mediaItems,playlist.startIndex,playlist.startPositionMs);player.prepare() }
                                finally{changing=false}
                                val autoplay=args.getBoolean("play",if(customCommand==ReaderCommands.OPEN)false else wasPlaying)
                                userWantsPlayback=autoplay
                                if(autoplay)player.play()
                                publish();scheduleFill()
                            }
                        }
                    }
                    response.set(SessionResult(SessionResult.RESULT_SUCCESS))
                }catch(e:CancellationException){response.cancel(false);throw e}
                catch(e:Exception){fail(e.message ?: "Playback command failed");response.set(SessionResult(SessionError.ERROR_UNKNOWN))}
            }
            return response
        }
        override fun onPlaybackResumption(session:MediaSession,controller:MediaSession.ControllerInfo):ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result=SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                android.util.Log.i("LorevelinKotlinTest","RESUME_CALLBACK")
            scope.launch {
                try {
                    val playlist=commands.withLock {
                        graph.library.initialize()
                        val id=graph.library.state.value.lastId ?: error("No previous article")
                        prepare(id)
                    }
                    result.set(playlist)
                } catch(e:CancellationException){result.cancel(false);throw e}
                catch(e:Exception){fail(e.message ?: "Could not resume playback");result.setException(e)}
            }
            return result
        }
    }
    override fun onGetSession(controllerInfo:MediaSession.ControllerInfo):MediaSession?=session
    override fun onDestroy() {
        active?.let { a ->
            val saved=snapshot
            graph.applicationScope.launch {
                try { graph.library.checkpoint(a.article.id,saved.progress,saved.progress>=1.0,a.voice.id) }
                catch(_:Exception){ /* Last successful periodic checkpoint remains on disk. */ }
            }
        }
        scope.cancel()
        session?.release();session=null
        player.release()
        super.onDestroy()
    }
}
