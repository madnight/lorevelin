package org.beuke.localreader

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class PlaybackServiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context
        get() = instrumentation.targetContext

    private fun until(description: String, seconds: Int = 45, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(150)
        }
        fail("Timeout waiting for $description: ${context.graph.playback.value}")
    }

    @Test
    fun offlineServiceHardwarePauseAndResumeAfterActivityClosed() {
        val article = runBlocking {
            context.graph.library.add(
                ImportedArticle(
                    "Long playback test",
                    ("Dies ist ein ausführlicher Test der stabilen Hintergrundwiedergabe. " +
                        "Wir prüfen, ob der Player zuverlässig anhält und fortgesetzt werden kann. ")
                        .repeat(60),
                    VoiceLanguage.GERMAN,
                )
            )
        }
        val scenario = ActivityScenario.launch(ReaderActivity::class.java)
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            future =
                MediaController.Builder(
                        context,
                        SessionToken(context, ComponentName(context, ReadingService::class.java)),
                    )
                    .buildAsync()
        }
        val controller = future.get(30, TimeUnit.SECONDS)
        try {
            lateinit var open:
                com.google.common.util.concurrent.ListenableFuture<
                    androidx.media3.session.SessionResult
                >
            instrumentation.runOnMainSync {
                open =
                    controller.sendCustomCommand(
                        ReaderCommands.OPEN,
                        Bundle().apply {
                            putString("id", article.id)
                            putBoolean("play", true)
                        },
                    )
            }
            assertEquals(0, open.get(60, TimeUnit.SECONDS).resultCode)
            until("real audio playing") { context.graph.playback.value.playing }
            scenario.close()
            until("background playback") { context.graph.playback.value.playing }
            Thread.sleep(1200)
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            manager.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE)
            )
            manager.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE)
            )
            until("media-button pause") { !context.graph.playback.value.playing }
            until("checkpoint persisted") {
                context.graph.library.state.value.articles.first { it.id == article.id }.progress >
                    0.0
            }
            val saved =
                context.graph.library.state.value.articles.first { it.id == article.id }.progress
            manager.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)
            )
            manager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            until("media-button resume") { context.graph.playback.value.playing }
            assertTrue(context.graph.playback.value.progress >= saved - .005)
            // Closing the prepared session forces Media3's resumption callback to rebuild it.
            lateinit var close:
                com.google.common.util.concurrent.ListenableFuture<
                    androidx.media3.session.SessionResult
                >
            instrumentation.runOnMainSync {
                close = controller.sendCustomCommand(ReaderCommands.CLOSE, Bundle.EMPTY)
            }
            assertEquals(0, close.get(30, TimeUnit.SECONDS).resultCode)
            assertTrue("Idle model was not released", runBlocking { context.graph.synthesis.releaseIdleModel() })
            // On-demand reconstruction from persistent lastId and progress, reopening the model.
            instrumentation.runOnMainSync { controller.play() }
            until("persistent playback resumption") { context.graph.playback.value.playing }
            assertEquals(article.id, context.graph.playback.value.articleId)
            assertTrue(context.graph.playback.value.progress >= saved - .005)
        } finally {
            instrumentation.runOnMainSync {
                controller.pause()
                controller.release()
            }
            scenario.close()
        }
    }

    /** Opt-in actual player measurements against a bounded, synthetic long-document workload. */
    @Test
    fun benchmarkPlaybackContinuity() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmarkPlayback") == "true")
        val article = runBlocking {
            context.graph.library.add(ImportedArticle(
                "Synthetic playback benchmark",
                "The library opens early. The visitors read a book. ".repeat(6000),
                VoiceLanguage.ENGLISH,
            ))
        }
        val scenario = ActivityScenario.launch(ReaderActivity::class.java)
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            future = MediaController.Builder(context,
                SessionToken(context, ComponentName(context, ReadingService::class.java))).buildAsync()
        }
        val controller = future.get(30, TimeUnit.SECONDS)
        val metrics = PlaybackMetrics()
        val baseline = Debug.getPss()
        try {
            instrumentation.runOnMainSync {
                controller.addListener(metrics)
                metrics.requested = SystemClock.elapsedRealtime()
                controller.sendCustomCommand(ReaderCommands.OPEN, Bundle().apply {
                    putString("id", article.id)
                    putBoolean("play", true)
                })
            }
            until("first playable media", 90) { metrics.firstPlaying > 0 }
            var peak = Debug.getPss()
            // Observe 10 real segments across playlist transitions, not only synthesis.
            until("ten segment transitions", 180) {
                peak = maxOf(peak, Debug.getPss())
                context.graph.playback.value.index >= 10
            }
            assertTrue("Long input exceeded 2 GiB sampled PSS", peak < 2L * 1024 * 1024)
            instrumentation.runOnMainSync {
                val result = metrics.result().put("baseline_pss_kib", baseline)
                    .put("peak_pss_kib", maxOf(peak, baseline))
                    .put("reached_segment", context.graph.playback.value.index)
                Log.i("LorevelinBenchmark", "PLAYBACK_RESULT $result")
            }
        } finally {
            lateinit var close: com.google.common.util.concurrent.ListenableFuture<
                androidx.media3.session.SessionResult>
            try {
                instrumentation.runOnMainSync {
                    controller.removeListener(metrics)
                    close = controller.sendCustomCommand(ReaderCommands.CLOSE, Bundle.EMPTY)
                }
                close.get(30, TimeUnit.SECONDS)
            } finally {
                instrumentation.runOnMainSync { controller.release() }
                scenario.close()
                runBlocking { context.graph.library.delete(article.id) }
            }
        }
    }

    /** Media3 state-level measurements; not a microphone or hardware underrun counter. */
    private class PlaybackMetrics : Player.Listener {
        var requested = 0L
        @Volatile var firstPlaying = 0L
        private var bufferingStarted = 0L
        private var bufferingCount = 0
        private var bufferingMs = 0L
        private var earlyEnded = 0

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && firstPlaying == 0L) firstPlaying = SystemClock.elapsedRealtime()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (firstPlaying == 0L) return
            val now = SystemClock.elapsedRealtime()
            if (playbackState == Player.STATE_BUFFERING && bufferingStarted == 0L) {
                bufferingStarted = now
                bufferingCount++
            } else if (playbackState != Player.STATE_BUFFERING && bufferingStarted > 0L) {
                bufferingMs += now - bufferingStarted
                bufferingStarted = 0L
            }
            // Benchmark stops well before end of document, so ENDED means queue starvation.
            if (playbackState == Player.STATE_ENDED) earlyEnded++
        }

        fun result() = JSONObject()
            .put("request_to_playing_ms", firstPlaying - requested)
            .put("rebuffer_count", bufferingCount)
            .put("rebuffer_ms", bufferingMs + if (bufferingStarted > 0L)
                SystemClock.elapsedRealtime() - bufferingStarted else 0L)
            .put("early_ended_count", earlyEnded)
    }

}
