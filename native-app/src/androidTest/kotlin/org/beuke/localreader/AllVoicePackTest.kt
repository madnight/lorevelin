package org.beuke.localreader

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AllVoicePackTest {
    /** Exercise the real packaged arrays, not just generated NPY fixtures. */
    @Test
    fun allAdvertisedVoiceEmbeddingsParse() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SpeechModel.entries.forEach { model ->
            val count = VoiceLanguage.entries.sumOf { validatePack(context, it, model) }
            assertEquals(VoiceLanguage.entries.sumOf { model.voices(it).size }, count)
        }
    }

    /** Stage one pinned pack at a time and validate its advertised entries. */
    private fun validatePack(context: Context, language: VoiceLanguage, model: SpeechModel): Int {
        val pack = File.createTempFile("voice-pack-", ".npz", context.cacheDir)
        try {
            context.assets.open(model.voicePackPath(language)).use { input ->
                pack.outputStream().use { output -> input.copyTo(output, FILE_BUFFER_BYTES) }
            }
            return ZipFile(pack).use { archive ->
                model.voices(language).forEach { validateEntry(archive, it) }
                model.voices(language).size
            }
        } finally {
            pack.delete()
        }
    }

    /** Check actual decoder output and row saturation for each named voice. */
    private fun validateEntry(archive: ZipFile, name: String) {
        val entry = requireNotNull(archive.getEntry("${name.lowercase(Locale.ROOT)}.npy"))
        assertTrue(entry.size in Npy.FILE_SIZE)
        val embedding = Npy.read(archive.getInputStream(entry).use { it.readBytes() })
        for (row in listOf(embedding.row(0), embedding.row(Int.MAX_VALUE))) {
            assertEquals(STYLE_DIMENSION, row.size)
            assertTrue(row.all(Float::isFinite))
        }
    }
}
