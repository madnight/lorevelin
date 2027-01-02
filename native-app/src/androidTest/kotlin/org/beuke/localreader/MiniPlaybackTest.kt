package org.beuke.localreader

import android.content.ComponentName
import android.content.ContextWrapper
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class MiniPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test
    fun sameNamedVoiceCannotRestoreDifferentModelOrRevision() {
        val root = File(context.cacheDir, "model-cache-${UUID.randomUUID()}")
        check(root.mkdirs())
        try {
            val isolated = object : ContextWrapper(context) {
                override fun getFilesDir(): File = root
            }
            val store = ResumeClipStore(isolated)
            val audio = File(root, "fixture.wav")
            WavWriter(audio).use { it.append(FloatArray(240)) }
            val nano = Voice(VoiceLanguage.ENGLISH, "Eleanor", SpeechModel.NANO)
            val mini = Voice(VoiceLanguage.ENGLISH, "Eleanor", SpeechModel.MINI)
            val speech = ResumeSpeech("Good morning.")
            val restored = File(root, "restored.wav")
            store.pin("fixture", nano, speech, PlaybackChunk(0, audio, 10))
            assertNull(store.restore("fixture", mini, 0, speech, restored))
            store.pin("fixture", mini, speech, PlaybackChunk(0, audio, 10))
            assertNull(store.restore("fixture", nano, 0, speech, restored))
            assertEquals(10L, requireNotNull(store.restore("fixture", mini, 0, speech, restored)))
            val metadata = File(root, "resume-audio-v1/clip.json")
            val record = JSONObject(metadata.readText())
            assertEquals(SpeechModel.MINI.revision, record.getString("modelRevision"))
            metadata.writeText(record.put("modelRevision", "old-revision").toString())
            assertTrue("Old metadata still permits a cold-resume attempt", store.hasPlayable())
            assertNull(store.restore("fixture", mini, 0, speech, restored))
        } finally {
            root.deleteRecursively()
        }
    }

    /** Test the real Media3 model-change command and model-specific article checkpoints. */
    @Test
    fun switchingModelClosesPlaylistAndReopensAtSameProgress() {
        val original = SpeechModelPreferences.get(context)
        val nano = Voice(VoiceLanguage.ENGLISH, "Martha", SpeechModel.NANO)
        val mini = Voice(VoiceLanguage.ENGLISH, "Eleanor", SpeechModel.MINI)
        val article = runBlocking {
            context.graph.library.add(
                ImportedArticle("Model switch fixture", "Good morning. Welcome home.", VoiceLanguage.ENGLISH)
            )
        }
        val scenario = ActivityScenario.launch(ReaderActivity::class.java)
        lateinit var future: ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            future = MediaController.Builder(
                context,
                SessionToken(context, ComponentName(context, ReadingService::class.java)),
            ).buildAsync()
        }
        val controller = future.get(30, TimeUnit.SECONDS)
        try {
            select(controller, SpeechModel.NANO)
            open(controller, article.id, nano, .25)
            val before = context.graph.playback.value.progress
            select(controller, SpeechModel.MINI)
            assertEquals(SpeechModel.MINI, SpeechModelPreferences.get(context))
            assertNull("Old playlist must be released", context.graph.playback.value.articleId)
            assertEquals(before, stored(article.id).progress, .005)
            open(controller, article.id, mini)
            assertEquals(before, context.graph.playback.value.progress, .005)
            assertEquals(mini.id, stored(article.id).voiceFor(SpeechModel.MINI))
            select(controller, SpeechModel.NANO)
            assertNull(context.graph.playback.value.articleId)
            assertEquals(before, stored(article.id).progress, .005)
            open(controller, article.id)
            assertEquals(before, context.graph.playback.value.progress, .005)
            assertEquals(nano.id, stored(article.id).voiceFor(SpeechModel.NANO))
            assertEquals(mini.id, stored(article.id).voiceFor(SpeechModel.MINI))
        } finally {
            try {
                send(controller, ReaderCommands.CLOSE, Bundle.EMPTY)
                select(controller, original)
            } finally {
                instrumentation.runOnMainSync { controller.release() }
                scenario.close()
                runBlocking { context.graph.library.delete(article.id) }
            }
        }
    }

    private fun stored(id: String): Article = context.graph.library.state.value.articles.first { it.id == id }

    private fun select(controller: MediaController, model: SpeechModel) =
        send(controller, ReaderCommands.MODEL, Bundle().apply { putString("model", model.name) })

    private fun open(controller: MediaController, id: String, voice: Voice? = null, progress: Double? = null) =
        send(controller, ReaderCommands.OPEN, Bundle().apply {
            putString("id", id)
            if (voice != null) putString("voice", voice.id)
            putBoolean("play", false)
            if (progress != null) putDouble("progress", progress)
        })

    private fun send(controller: MediaController, command: SessionCommand, args: Bundle) {
        lateinit var response: ListenableFuture<SessionResult>
        instrumentation.runOnMainSync { response = controller.sendCustomCommand(command, args) }
        assertEquals(0, response.get(120, TimeUnit.SECONDS).resultCode)
    }
}
