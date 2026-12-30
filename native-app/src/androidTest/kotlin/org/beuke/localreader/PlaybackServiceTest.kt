package org.beuke.localreader

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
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
                    ("Dies ist ein ausführlicher Test der stabilen Hintergrundwiedergabe. Wir prüfen, ob der Player zuverlässig anhält und fortgesetzt werden kann. ")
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
            // On-demand reconstruction from persistent lastId and progress.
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
}
