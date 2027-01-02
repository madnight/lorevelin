package org.beuke.localreader

import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

private val readerFollowSaver = listSaver<ReaderFollowState, Int>(
    save = { listOf(if (it.following) 1 else 0, it.manualWindow, it.request) },
    restore = { ReaderFollowState(it[0] == 1, it[1], it[2]) },
)

/** Keeps transient navigation intent separate from immutable reader-follow state. */
internal class ReaderFollowUi(
    private val saved: MutableState<ReaderFollowState>,
    val navigation: ReaderNavigationIntent,
    val anchor: ReaderPlaybackAnchor?,
    val window: Int,
) {
    val state: ReaderFollowState get() = saved.value

    /** A user interaction freezes the currently visible text window. */
    fun detach(window: Int = this.window) {
        navigation.next()
        saved.value = state.detach(window)
    }

    /** Explicit playback or navigation requests follow even at the same playlist index. */
    fun resume() {
        navigation.next()
        saved.value = state.resume()
    }

    /** A new article starts in follow mode, independent of the previous article. */
    fun reset() {
        navigation.next()
        saved.value = ReaderFollowState()
    }
}

/** Resolve follow state from the real playlist instead of its delayed persisted checkpoint. */
@Composable
internal fun rememberReaderFollow(
    plan: ReadingPlan?,
    selected: String?,
    progress: Double,
    playback: PlaybackSnapshot,
    latest: () -> PlaybackSnapshot,
): ReaderFollowUi {
    val saved = rememberSaveable(selected, stateSaver = readerFollowSaver) {
        mutableStateOf(ReaderFollowState())
    }
    val navigation = remember { ReaderNavigationIntent() }
    val anchor = activeReaderAnchor(plan, selected, playback)
    val savedIndex = remember(plan) { savedReaderIndex(plan, progress) }
    var lastAnchor by remember(plan) { mutableStateOf<ReaderPlaybackAnchor?>(null) }
    SideEffect {
        if (anchor != null && lastAnchor != anchor) lastAnchor = anchor
    }
    // While the service replaces its playlist, retain the last real window, not a stale checkpoint.
    val window = saved.value.window(anchor?.index ?: lastAnchor?.index ?: savedIndex, plan?.segments?.size ?: 0)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // If collection has not caught up yet, its next anchor change will align the reader.
        if (anchor != null && anchor == activeReaderAnchor(plan, selected, latest()))
            saved.value = saved.value.refresh()
    }
    return ReaderFollowUi(saved, navigation, anchor, window)
}

/** Own a single media controller connection for the life of the Compose reader. */
@UnstableApi
@Composable
internal fun rememberReaderController(context: Context, onError: (String) -> Unit): State<MediaController?> {
    val latestError by rememberUpdatedState(onError)
    val controller = remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(context) {
        val future = MediaController.Builder(
            context, SessionToken(context, ComponentName(context, ReadingService::class.java)),
        ).buildAsync()
        future.addListener(
            {
                try {
                    controller.value = future.get()
                } catch (e: ExecutionException) {
                    latestError(e.cause?.message ?: "Could not connect to playback service")
                } catch (_: CancellationException) {
                    // The activity can dispose the connection before the future completes.
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    latestError(e.message ?: "Playback connection interrupted")
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose { MediaController.releaseFuture(future) }
    }
    return controller
}
