package org.beuke.localreader

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two separate instrument invocations with an OS background-process kill between them. The shell
 * harness never force-stops the application.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class ColdResumeTest {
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
    fun seed() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("coldPhase") == "seed")
        val article = runBlocking {
            context.graph.library.add(
                ImportedArticle(
                    "Cold resume fixture",
                    ("Dies ist ein Test der gespeicherten Bluetooth-Wiedergabe. " +
                        "Die Position muss nach dem Neustart stimmen. ")
                        .repeat(50),
                    VoiceLanguage.GERMAN,
                )
            )
        }
        val activity = ActivityScenario.launch(ReaderActivity::class.java)
        lateinit var future: ListenableFuture<MediaController>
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
            lateinit var open: ListenableFuture<SessionResult>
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
            assertEquals(0, open.get(50, TimeUnit.SECONDS).resultCode)
            until("playing") { context.graph.playback.value.playing }
            Thread.sleep(1500)
            instrumentation.runOnMainSync { controller.pause() }
            until("position and cold audio checkpoint") {
                context.graph.library.state.value.articles.first { it.id == article.id }.progress >
                    0 && context.graph.clips.hasPlayable()
            }
            assertEquals(article.id, context.graph.library.state.value.lastId)
            android.util.Log.i(
                "LorevelinKotlinTest",
                "COLD_SEED progress=${context.graph.library.state.value.articles.first{it.id==article.id}.progress}",
            )
        } finally {
            instrumentation.runOnMainSync { controller.release() }
            activity.close()
            context.stopService(Intent(context, ReadingService::class.java))
        }
    }
}
