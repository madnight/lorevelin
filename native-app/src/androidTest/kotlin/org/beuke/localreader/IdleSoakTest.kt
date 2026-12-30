package org.beuke.localreader

import android.content.ComponentName
import android.content.Context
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Real elapsed-time test, intentionally a separate CI soak job. No claim of physical Bluetooth. */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class IdleSoakTest {
    @Test fun resumeAfterSixtyMinutesScreenOff() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val minutes=InstrumentationRegistry.getArguments().getString("soakMinutes")?.toIntOrNull() ?: 0
        assumeTrue(minutes in 1..65)
        val context=instrumentation.targetContext
        val graph=context.graph
        fun shell(command:String) {
            instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
            }
        }
        fun until(description:String,seconds:Int=45,condition:()->Boolean) {
            val deadline=SystemClock.elapsedRealtime()+seconds*1000L
            while(SystemClock.elapsedRealtime()<deadline){if(condition())return;Thread.sleep(150)}
            fail("Timed out: $description; ${graph.playback.value}")
        }
        val article=runBlocking { graph.library.add(ImportedArticle("One-hour idle recovery",
            ("Wir testen die dauerhafte Wiedergabe. Dieser Text ist bewusst lang genug, um die Wiederaufnahme zu prüfen. ").repeat(200),VoiceLanguage.GERMAN)) }
        val activity=ActivityScenario.launch(ReaderActivity::class.java)
        lateinit var future:ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            future=MediaController.Builder(context,SessionToken(context,ComponentName(context,ReadingService::class.java))).buildAsync()
        }
        val controller=future.get(30,TimeUnit.SECONDS)
        var released=false
        try {
            lateinit var open:ListenableFuture<SessionResult>
            instrumentation.runOnMainSync {open=controller.sendCustomCommand(ReaderCommands.OPEN,Bundle().apply{putString("id",article.id);putBoolean("play",true)})}
            assertEquals(0,open.get(50,TimeUnit.SECONDS).resultCode)
            until("playing") {graph.playback.value.playing}
            Thread.sleep(2500)
            shell("input keyevent 127")
            until("paused") {!graph.playback.value.playing}
            until("checkpoint stored") {graph.library.state.value.articles.first{it.id==article.id}.progress>0}
            val p=graph.library.state.value.articles.first{it.id==article.id}.progress
            activity.close()
            instrumentation.runOnMainSync {controller.release()}
            released=true
            shell("input keyevent 223") // sleep screen
            shell("dumpsys battery unplug")
            shell("dumpsys deviceidle force-idle")
            val deadline=SystemClock.elapsedRealtime()+minutes*60_000L
            android.util.Log.i("LorevelinKotlinTest","Idle soak started for $minutes minutes")
            while(SystemClock.elapsedRealtime()<deadline)Thread.sleep(minOf(30_000L,(deadline-SystemClock.elapsedRealtime()).coerceAtLeast(1)))
            shell("dumpsys deviceidle unforce")
            shell("input keyevent 126") // media play through Android system routing
            until("resume from external media play after idle",60) {graph.playback.value.playing}
            assertEquals(article.id,graph.playback.value.articleId)
            assertTrue(graph.playback.value.progress>=p-.002)
            android.util.Log.i("LorevelinKotlinTest","PASS idle soak for $minutes minutes")
            shell("input keyevent 127")
        }finally{
            shell("dumpsys deviceidle unforce")
            shell("dumpsys battery reset")
            shell("input keyevent 224")
            if(!released)instrumentation.runOnMainSync {controller.release()}
            activity.close()
        }
    }
}
