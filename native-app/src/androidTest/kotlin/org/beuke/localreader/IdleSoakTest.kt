package org.beuke.localreader

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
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

/** Real elapsed-time test, intentionally a separate CI soak job. No claim of physical Bluetooth. */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class IdleSoakTest {
    @Test
    fun resumeAfterSixtyMinutesScreenOff() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val minutes =
            InstrumentationRegistry.getArguments().getString("soakMinutes")?.toIntOrNull() ?: 0
        assumeTrue(minutes in 1..65)
        val context = instrumentation.targetContext
        val graph = context.graph
        fun shell(command: String): String =
            instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
            }
        fun until(description: String, seconds: Int = 45, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + seconds * 1000L
            while (SystemClock.elapsedRealtime() < deadline) {
                if (condition()) return
                Thread.sleep(150)
            }
            fail("Timed out: $description; ${graph.playback.value}")
        }
        val article = runBlocking {
            graph.library.add(
                ImportedArticle(
                    "One-hour idle recovery",
                    (1..200).joinToString("\n") {
                        "Abschnitt $it. Wir testen die dauerhafte Wiedergabe. " +
                            "Dieser Text ist bewusst lang genug, um die Wiederaufnahme zu prüfen."
                    },
                    VoiceLanguage.GERMAN,
                )
            )
        }
        val seed = 0.55
        runBlocking { graph.library.checkpoint(article.id, seed, activate = false) }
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
        var released = false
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
            until("playing at the saved mid-document position") {
                graph.playback.value.playing &&
                    graph.playback.value.articleId == article.id &&
                    graph.playback.value.progress in seed - .001..seed + .01
            }
            Thread.sleep(2500)
            shell("input keyevent 127")
            until("paused") { !graph.playback.value.playing }
            val paused = graph.playback.value.progress
            until("checkpoint stored at paused position") {
                kotlin.math.abs(
                    graph.library.state.value.articles.first { it.id == article.id }.progress -
                        paused
                ) < .0001
            }
            val p = graph.library.state.value.articles.first { it.id == article.id }.progress
            assertTrue("Checkpoint must be mid-document: $p", p in 0.54..0.57)
            // Exercise the new reclamation path before the actual elapsed-time sleep.
            // A bounded prefetch can still be active just after pause; wait for its lease to end.
            until("idle native model released", 30) {
                runBlocking { graph.synthesis.releaseIdleModel() }
            }
            activity.close()
            instrumentation.runOnMainSync { controller.release() }
            released = true
            shell("input keyevent 223") // sleep screen
            shell("dumpsys battery unplug")
            shell("dumpsys deviceidle force-idle")
            val idleState = shell("dumpsys deviceidle get deep").trim()
            assertEquals("Deep idle must be active", "IDLE", idleState)
            val deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
            android.util.Log.i(
                "LorevelinKotlinTest",
                "Idle soak started for $minutes minutes at progress=$p (deep=$idleState)",
            )
            while (SystemClock.elapsedRealtime() < deadline) Thread.sleep(
                minOf(30_000L, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            )
            shell("dumpsys deviceidle unforce")
            android.util.Log.i(
                "LorevelinKotlinTest",
                "Media sessions before resume: " + shell("cmd media_session list-sessions").trim(),
            )
            // Dispatch through MediaSessionService, not a display-dependent injected key.
            shell("cmd media_session dispatch play")
            until("resume from external media play after idle", 60) { graph.playback.value.playing }
            assertEquals(article.id, graph.playback.value.articleId)
            val resumed = graph.playback.value.progress
            assertTrue(
                "Resume must stay near checkpoint: saved=$p resumed=$resumed",
                kotlin.math.abs(resumed - p) <= .002,
            )
            android.util.Log.i(
                "LorevelinKotlinTest",
                "PASS idle soak for $minutes minutes; saved=$p resumed=$resumed",
            )
            shell("input keyevent 127")
        } finally {
            shell("dumpsys deviceidle unforce")
            shell("dumpsys battery reset")
            shell("input keyevent 224")
            if (!released) instrumentation.runOnMainSync { controller.release() }
            activity.close()
        }
    }
}
