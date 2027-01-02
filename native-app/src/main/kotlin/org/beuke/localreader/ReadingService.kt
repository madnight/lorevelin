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
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.File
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

/** Application-private Media3 command identifiers. */
internal object ReaderCommands {
    val OPEN = SessionCommand("org.beuke.localreader.OPEN", Bundle.EMPTY)
    val SEEK = SessionCommand("org.beuke.localreader.SEEK", Bundle.EMPTY)
    val VOICE = SessionCommand("org.beuke.localreader.VOICE", Bundle.EMPTY)
    val MARK = SessionCommand("org.beuke.localreader.MARK", Bundle.EMPTY)
    val CLOSE = SessionCommand("org.beuke.localreader.CLOSE", Bundle.EMPTY)
    val STEP = SessionCommand("org.beuke.localreader.STEP", Bundle.EMPTY)
    val SPEED = SessionCommand("org.beuke.localreader.SPEED", Bundle.EMPTY)
    val SLEEP = SessionCommand("org.beuke.localreader.SLEEP", Bundle.EMPTY)
    val MODEL = SessionCommand("org.beuke.localreader.MODEL", Bundle.EMPTY)
    val ALL = listOf(OPEN, SEEK, VOICE, MARK, CLOSE, STEP, SPEED, SLEEP, MODEL)
}

/** Foreground Media3 playback service owning the player, prefetch queue and resume checkpoints. */
@UnstableApi
class ReadingService : MediaSessionService() {
    private companion object {
        const val UPDATE_INTERVAL_MS = 1000L
        const val CHECKPOINT_TICKS = 5
        const val QUEUE_TARGET = 3
        // A progress of 1.0 is a plan sentinel, not a playable segment.
        const val MAX_PLAYABLE_PROGRESS = 0.999999999
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Mutex()
    private val checkpoints = Mutex()
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null

    private data class Active(
        val article: Article,
        val plan: ReadingPlan,
        val voice: Voice,
        val pacing: PausePacing,
        val generation: Long,
        var next: Int,
        val files: MutableMap<String, PlaybackChunk> = linkedMapOf(),
    )

    private var active: Active? = null
    private var generation = 0L
    private var fillJob: Job? = null
    private var changing = false
    private var snapshot = PlaybackSnapshot()
    private var ticks = 0
    private var userWantsPlayback = false
    private var playbackError: String? = null
    private var sleepAt = 0L
    private var speed = 1f
    private val preferences by lazy { getSharedPreferences("playback-settings", MODE_PRIVATE) }
    private val audioDir by lazy { File(cacheDir, "reader-playback-v1").apply { mkdirs() } }

    /** Create and configure the Media3 player, session, listeners and periodic checkpoint loop. */
    override fun onCreate() {
        super.onCreate()
        // Previous process's session chunks are not reusable; persisted checkpoints are.
        audioDir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        player =
            ExoPlayer.Builder(this)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build()
        speed = runCatching { preferences.getFloat("speed", 1f) }.getOrDefault(1f)
            .takeIf(::validPlaybackSpeed) ?: 1f
        player.setPlaybackSpeed(speed)
        publishPreferences()
        player.addListener(
            object : Player.Listener {
                /**
                 * Publish the new segment, persist progress and replenish the bounded playback
                 * queue.
                 */
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (changing) return
                    if (mediaItem != null) {
                        publish()
                        scope.launch {
                            save()
                            trimPast()
                        }
                        scheduleFill()
                    }
                }

                /** Track the playback intent and checkpoint immediately when playback is paused. */
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (changing) return
                    userWantsPlayback = playWhenReady
                    publish()
                    if (!playWhenReady) scope.launch { save() } else scheduleFill()
                }

                /** Publish observed playback status and emit debug-only test evidence. */
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!changing) {
                        publish()
                        if (
                            isPlaying &&
                                applicationInfo.flags and
                                    android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
                        )
                            android.util.Log.i(
                                "LorevelinKotlinTest",
                                "PLAYING progress=${snapshot.progress}",
                            )
                    }
                }

                /** Detect completion of the final segment or schedule additional audio. */
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (changing) return
                    publish()
                    if (playbackState == Player.STATE_ENDED) {
                        val a = active ?: return
                        val c = player.currentMediaItem?.mediaId?.let(a.files::get)
                        if (c != null && c.index == a.plan.segments.lastIndex) {
                            userWantsPlayback = false
                            scope.launch { save() }
                        } else scheduleFill()
                    }
                }

                /** Record the playback failure for recovery by the UI. */
                override fun onPlayerError(error: PlaybackException) {
                    fail(error.message ?: "Playback failed")
                }
            }
        )
        val intent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, ReaderActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        session =
            MediaSession.Builder(this, player)
                .setSessionActivity(intent)
                .setCallback(callback)
                .build()
        scope.launch {
            while (true) {
                delay(UPDATE_INTERVAL_MS)
                updateSleepTimer()
                if (!changing && active != null) {
                    publish()
                    if (++ticks >= CHECKPOINT_TICKS) {
                        save()
                        ticks = 0
                    }
                }
            }
        }
    }

    /** Publish the current rate and monotonic sleep countdown to every attached reader screen. */
    private fun publishPreferences() {
        graph.updatePlaybackPreferences(
            PlaybackPreferences(speed, sleepMinutesRemaining(sleepAt, android.os.SystemClock.elapsedRealtime()))
        )
    }

    /** Serialize deadline expiry with playlist changes so a pending seek cannot restart playback. */
    private suspend fun updateSleepTimer() {
        if (sleepAt != 0L && android.os.SystemClock.elapsedRealtime() >= sleepAt) {
            commands.withLock {
                if (sleepAt != 0L && android.os.SystemClock.elapsedRealtime() >= sleepAt) {
                    sleepAt = 0
                    userWantsPlayback = false
                    player.pause()
                    save()
                }
            }
        }
        publishPreferences()
    }

    /** Change the speaker's speed without regenerating WAV chunks or changing progress. */
    private fun setSpeed(requested: Float) {
        require(validPlaybackSpeed(requested)) { "Invalid playback speed" }
        player.setPlaybackSpeed(requested)
        speed = requested
        preferences.edit().putFloat("speed", requested).apply()
        publishPreferences()
    }

    /** Set or cancel the sleep timer independently of the visible activity. */
    private fun setSleepTimer(minutes: Int) {
        sleepAt = sleepDeadline(android.os.SystemClock.elapsedRealtime(), minutes)
        publishPreferences()
    }

    /** Derive and publish an immutable snapshot from the current media item and player state. */
    private fun publish(message: String? = null, loading: Boolean? = null) {
        val a = active ?: return
        val current = player.currentMediaItem?.mediaId?.let(a.files::get)
        val fraction =
            if (current != null && current.durationMs > 0)
                (player.currentPosition.toDouble() / current.durationMs).coerceIn(0.0, 1.0)
            else 0.0
        val index = current?.index ?: snapshot.index
        val completed =
            player.playbackState == Player.STATE_ENDED &&
                current?.index == a.plan.segments.lastIndex
        val p =
            when {
                completed -> 1.0
                current != null -> a.plan.progress(Position(index, fraction))
                else -> snapshot.progress
            }
        val status = message ?: playbackError ?: playbackStatus(completed, loading == true)
        snapshot =
            PlaybackSnapshot(
                a.article.id,
                index,
                p,
                player.isPlaying,
                loading ?: (player.playbackState == Player.STATE_BUFFERING),
                status,
                a.plan.mode,
                a.generation,
            )
        graph.updatePlayback(snapshot)
    }

    private fun playbackStatus(completed: Boolean, loading: Boolean) = when {
        player.playbackState == Player.STATE_BUFFERING -> "Buffering offline audio…"
        player.isPlaying -> "Playing offline"
        completed -> "Completed"
        loading -> "Preparing offline audio…"
        else -> "Paused"
    }

    /** Serialize progress checkpoints and cache the currently playable audio segment. */
    private suspend fun save(requireCheckpoint: Boolean = false) =
        checkpoints.withLock {
            val a = active ?: return@withLock
            publish()
            val p = snapshot.progress
            try {
                graph.library.checkpoint(a.article.id, p, p >= 1.0, a.voice.id, model = a.voice.model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requireCheckpoint) throw e
                graph.updatePlayback(
                    snapshot.copy(message = "Progress could not be saved: ${e.message}")
                )
            }
            val current = player.currentMediaItem?.mediaId?.let(a.files::get)
            if (current != null) pinClip(a, current)
        }

    /** Pin a bounded resume clip on IO without failing playback if the cache cannot be written. */
    private suspend fun pinClip(a: Active, chunk: PlaybackChunk) {
        if (!chunk.cacheable) return
        try {
            withContext(Dispatchers.IO) {
                graph.clips.pin(
                    a.article.id, a.voice,
                    resumeSpeech(a.plan, chunk.index, a.pacing),
                    chunk,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(
                "LorevelinResume",
                "Resume audio cache unavailable; position remains saved",
                e,
            )
        }
    }

    /** Remove obsolete media items and release their temporary audio files. */
    private fun trimPast() {
        // Run only on main. Keep current and future segments, remove old files after removal from
        // player.
        val past = player.currentMediaItemIndex
        if (past > 0 && past < player.mediaItemCount) {
            val a = active ?: return
            val old = (0 until past).map { player.getMediaItemAt(it).mediaId }
            player.removeMediaItems(0, past)
            old.forEach { id -> a.files.remove(id)?.file?.delete() }
        }
    }

    /** Restore a matching cached segment or synthesize a bounded WAV for a playlist item. */
    private suspend fun generate(
        a: Active,
        index: Int,
        resume: Boolean = false,
    ): Pair<MediaItem, PlaybackChunk> {
        val file = File.createTempFile("g${a.generation}-s${index}-", ".wav", audioDir)
        try {
            var cacheable = true
            val duration =
                withContext(Dispatchers.IO) {
                    val cached =
                        if (resume)
                            graph.clips.restore(
                                a.article.id,
                                a.voice,
                                index,
                                resumeSpeech(a.plan, index, a.pacing),
                                file,
                            )
                        else null
                    if (cached != null) cached
                    else
                        WavWriter(file, MAX_CLIP_PCM_BYTES).use { writer ->
                            cacheable = renderReaderAudio(graph.synthesis, a.plan, index, a.voice, writer, a.pacing)
                            writer.durationMs.also { require(it > 0) { "Empty synthesized audio" } }
                        }
                }
            val chunk = PlaybackChunk(index, file, duration, cacheable)
            val item =
                MediaItem.Builder()
                    .setMediaId("${a.generation}:$index")
                    .setUri(file.toURI().toString())
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(a.article.title)
                            .setAlbumTitle("Lorevelin")
                            .build()
                    )
                    .build()
            return item to chunk
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    /** Save the previous session, cancel prefetch and clear playback state and temporary files. */
    private suspend fun reset(requireCheckpoint: Boolean = false) {
        changing = true
        try {
            // Stop the playback clock before saving so the next model resumes at this position.
            player.pause()
            userWantsPlayback = false
            fillJob?.cancelAndJoin()
            fillJob = null
            if (active != null) save(requireCheckpoint)
            player.clearMediaItems()
            active?.files?.values?.forEach { it.file.delete() }
            active?.plan?.close()
            active = null
            generation++
            playbackError = null
            snapshot = PlaybackSnapshot()
            graph.updatePlayback(snapshot)
            userWantsPlayback = false
        } finally {
            changing = false
        }
    }

    /** Construct an initial playlist from persisted progress and prime the resume cache. */
    private suspend fun prepare(
        id: String,
        override: Double? = null,
        voiceOverride: String? = null,
    ): MediaSession.MediaItemsWithStartPosition {
        check(!graph.isTranscribing) { "Finish the current transcription first" }
        check(
            graph.export.state.value !is ExportState.Running &&
                graph.export.state.value !is ExportState.Saving
        ) {
            "Finish or cancel audio export first"
        }
        check(graph.imports.state.value !is ImportState.Running) {
            "Finish or cancel document import first"
        }
        graph.library.initialize()
        val mode = active?.takeIf { it.article.id == id }?.plan?.mode ?: graph.readerSegmentation.value
        reset()
        val article =
            graph.library.state.value.articles.firstOrNull { it.id == id }
                ?: error("Article not found")
        val plan = documentPlan(graph.library, article, cacheDir, mode)
        if (plan.segments.isEmpty()) {
            plan.close()
            error("No readable segments")
        }
        // Snapshot the preferred model once; every queued chunk uses this immutable Voice.
        val model = SpeechModelPreferences.get(this)
        val voice = Voice.resolve(voiceOverride ?: article.voiceFor(model), article.language, model)
        val p = if (override != null) override else if (article.complete) 0.0 else article.progress
        val seek = plan.seek(p.coerceIn(0.0, MAX_PLAYABLE_PROGRESS))
        val a = Active(article, plan, voice, PausePreferences.get(this), ++generation, seek.index + 1)
        active = a
        snapshot =
            PlaybackSnapshot(
                id,
                seek.index,
                plan.progress(seek),
                false,
                true,
                "Preparing offline voice…",
                plan.mode,
                a.generation,
            )
        graph.updatePlayback(snapshot)
        graph.library.checkpoint(id, snapshot.progress, false, voice.id, model = voice.model)
        val clock = android.os.SystemClock.elapsedRealtime()
        val (item, chunk) = generate(a, seek.index, resume = true)
        android.util.Log.i(
            "LorevelinKotlinTest",
            "Resume clip ready in ${android.os.SystemClock.elapsedRealtime()-clock} ms",
        )
        if (active !== a) {
            chunk.file.delete()
            error("Playback request was replaced")
        }
        a.files[item.mediaId] = chunk
        pinClip(a, chunk)
        return MediaSession.MediaItemsWithStartPosition(
            listOf(item),
            0,
            (chunk.durationMs * seek.fraction).toLong(),
        )
    }

    /** Prefetch a bounded number of subsequent segments without overlapping synthesis jobs. */
    private fun scheduleFill() {
        val a = active ?: return
        val busy = changing || fillJob?.isActive == true
        val hasNext = a.next < a.plan.segments.size && player.mediaItemCount > 0
        if (busy || playbackError != null || !hasNext) return
        fillJob =
            scope.launch {
                try {
                    while (
                        active === a &&
                            a.next < a.plan.segments.size &&
                            player.mediaItemCount - player.currentMediaItemIndex < QUEUE_TARGET
                    ) {
                        ensureActive()
                        val index = a.next
                        val (item, chunk) = generate(a, index)
                        if (active !== a) {
                            chunk.file.delete()
                            return@launch
                        }
                        a.files[item.mediaId] = chunk
                        a.next++
                        appendMediaItem(item)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(e.message ?: "Could not synthesize next segment")
                }
            }
    }

    private fun appendMediaItem(item: MediaItem) {
        val ended = player.playbackState == Player.STATE_ENDED
        player.addMediaItem(item)
        if (ended) {
            player.seekToDefaultPosition(player.mediaItemCount - 1)
            player.prepare()
            if (userWantsPlayback) player.play()
        }
    }

    /** Pause and retain the playback error until an explicit reset. */
    private fun fail(message: String) {
        playbackError = "Playback error: $message"
        userWantsPlayback = false
        player.pause()
        publish(loading = false)
        scope.launch { save() }
    }

    /** Execute a trusted app command while the caller owns the command mutex. */
    private suspend fun executeCommand(command: SessionCommand, args: Bundle) {
        val wasPlaying = player.playWhenReady
        when (command.customAction) {
            ReaderCommands.CLOSE.customAction -> reset()
            ReaderCommands.MARK.customAction -> markArticle(args)
            ReaderCommands.SPEED.customAction -> setSpeed(args.getFloat("speed", Float.NaN))
            ReaderCommands.SLEEP.customAction -> setSleepTimer(args.getInt("minutes", -1))
            ReaderCommands.MODEL.customAction -> switchModel(args)
            else -> openPosition(command, args, wasPlaying)
        }
    }

    /** Stop and checkpoint the old playlist before persisting a model for the next Play. */
    private suspend fun switchModel(args: Bundle) {
        val model = SpeechModel.entries.firstOrNull { it.name == args.getString("model") }
            ?: error("Invalid speech model")
        if (SpeechModelPreferences.get(this) == model) return
        reset(requireCheckpoint = true)
        // A running export has its own pinned model. No new reader synthesis is needed here.
        withContext(Dispatchers.IO) { SpeechModelPreferences.set(this@ReadingService, model) }
    }

    /** Persist a completion choice without disturbing a different active article. */
    private suspend fun markArticle(args: Bundle) {
        val id = checkNotNull(args.getString("id"))
        if (active?.article?.id == id) reset()
        val done = args.getBoolean("complete")
        graph.library.checkpoint(id, if (done) 1.0 else 0.0, done, activate = false)
        withContext(Dispatchers.IO) { graph.clips.clearIf(id) }
    }

    /** Determine the requested seek in normalized article-progress space. */
    private fun requestedPosition(command: SessionCommand, args: Bundle): Double? =
        when {
            args.containsKey("progress") -> args.getDouble("progress")
            command == ReaderCommands.VOICE -> snapshot.progress
            command == ReaderCommands.STEP ->
                active?.let { a ->
                    a.plan.progress(
                        Position(
                            (snapshot.index + args.getInt("delta")).coerceIn(
                                0,
                                a.plan.segments.lastIndex,
                            ),
                            0.0,
                        )
                    )
                }
            else -> null
        }

    /** Rebuild the playlist for an article, voice or position while preserving autoplay intent. */
    private suspend fun openPosition(command: SessionCommand, args: Bundle, wasPlaying: Boolean) {
        val id = args.getString("id") ?: active?.article?.id ?: error("No article selected")
        val playlist = prepare(id, requestedPosition(command, args), args.getString("voice"))
        changing = true
        try {
            player.setMediaItems(playlist.mediaItems, playlist.startIndex, playlist.startPositionMs)
            player.prepare()
        } finally {
            changing = false
        }
        val autoplay =
            args.getBoolean("play", if (command == ReaderCommands.OPEN) false else wasPlaying)
        userWantsPlayback = autoplay
        if (autoplay) player.play()
        publish()
        scheduleFill()
    }

    private val callback =
        object : MediaSession.Callback {
            /**
             * Authorize trusted media controllers and restrict application-specific commands to the
             * app.
             */
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult {
                if (controller.packageName != packageName && !controller.isTrusted)
                    return MediaSession.ConnectionResult.reject()
                val playerCommands =
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .remove(Player.COMMAND_SET_MEDIA_ITEM)
                        .remove(Player.COMMAND_SET_SPEED_AND_PITCH)
                        .build()
                val builder =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailablePlayerCommands(playerCommands)
                if (controller.packageName == packageName) {
                    val available =
                        MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    ReaderCommands.ALL.forEach { available.add(it) }
                    builder.setAvailableSessionCommands(available.build())
                }
                return builder.build()
            }

            /** Serialize an authorized custom command and complete its Media3 result future. */
            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle,
            ): ListenableFuture<SessionResult> {
                if (controller.packageName != packageName)
                    return Futures.immediateFuture(
                        SessionResult(SessionError.ERROR_PERMISSION_DENIED)
                    )
                val response = SettableFuture.create<SessionResult>()
                scope.launch {
                    try {
                        commands.withLock { executeCommand(customCommand, args) }
                        response.set(SessionResult(SessionResult.RESULT_SUCCESS))
                    } catch (e: CancellationException) {
                        response.cancel(false)
                        throw e
                    } catch (e: Exception) {
                        fail(e.message ?: "Playback command failed")
                        response.set(SessionResult(SessionError.ERROR_UNKNOWN))
                    }
                }
                return response
            }

            /** Reconstruct the last article playlist for system media-key playback resumption. */
            override fun onPlaybackResumption(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                if (
                    applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE !=
                        0
                )
                    android.util.Log.i("LorevelinKotlinTest", "RESUME_CALLBACK")
                scope.launch {
                    try {
                        val playlist =
                            commands.withLock {
                                graph.library.initialize()
                                val id =
                                    graph.library.state.value.lastId ?: error("No previous article")
                                prepare(id)
                            }
                        result.set(playlist)
                    } catch (e: CancellationException) {
                        result.cancel(false)
                        throw e
                    } catch (e: Exception) {
                        fail(e.message ?: "Could not resume playback")
                        result.setException(e)
                    }
                }
                return result
            }
        }

    /** Expose the active Media3 session to connected controllers. */
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Save the last known progress, cancel service work and release the media player. */
    override fun onDestroy() {
        active?.let { a ->
            val saved = snapshot
            graph.applicationScope.launch {
                try {
                    graph.library.checkpoint(
                        a.article.id,
                        saved.progress,
                        saved.progress >= 1.0,
                        a.voice.id,
                        model = a.voice.model,
                    )
                } catch (_: Exception) {
                    /* Last successful periodic checkpoint remains on disk. */
                }
            }
        }
        scope.cancel()
        active?.plan?.close()
        active?.files?.values?.forEach { it.file.delete() }
        sleepAt = 0
        publishPreferences()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }
}
