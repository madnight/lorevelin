package org.beuke.localreader

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ResumeClipStoreTest {
    @Test
    fun metadataWriteFailureRetainsOldClipAndRemovesUnpublishedWav() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "resume-test-${UUID.randomUUID()}")
        check(root.mkdirs())
        try {
            val isolated = object : ContextWrapper(context) {
                override fun getFilesDir(): File = root
            }
            val store = ResumeClipStore(isolated)
            val audio = File(root, "fixture.wav")
            WavWriter(audio).use { it.append(FloatArray(240)) }
            val voice = Voice.resolve("auto", VoiceLanguage.ENGLISH)
            val first = ResumeSpeech("First segment.")
            store.pin("fixture", voice, first, PlaybackChunk(0, audio, 10))
            val cache = File(root, "resume-audio-v1")
            val before = wavNames(cache)
            assertEquals(1, before.size)

            // AtomicFile.openRead removes a stale empty staging directory. A nonempty
            // directory survives this recovery and makes startWrite fail deterministically.
            val blocked = File(cache, "clip.json.new")
            check(blocked.mkdir())
            File(blocked, "obstruction").writeText("test fixture")
            try {
                store.pin("fixture", voice, ResumeSpeech("Next segment."), PlaybackChunk(1, audio, 10))
                fail("Expected metadata publication failure")
            } catch (_: IOException) {
                // Real AtomicFile failure, not a mock of the cleanup path.
            }
            assertEquals(before, wavNames(cache))
            val restored = File(root, "restored.wav")
            assertEquals(10L, requireNotNull(store.restore("fixture", voice, 0, first, restored)))
            assertTrue(audio.readBytes().contentEquals(restored.readBytes()))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun wavNames(directory: File): Set<String> =
        directory.listFiles().orEmpty().filter { it.isFile && it.extension == "wav" }.map { it.name }.toSet()
}
