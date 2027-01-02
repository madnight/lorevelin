package org.beuke.localreader

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExportRenderConfigTest {
    private val language = VoiceLanguage.ENGLISH
    private val nano = Voice(language, "Eleanor", SpeechModel.NANO)
    private val mini = Voice(language, "Eleanor", SpeechModel.MINI)

    @Test
    fun queuedModelAndVoiceRemainImmutableAcrossPreferenceChange() {
        val snapshot = ExportRenderConfig(mini, PausePacing.LONG, ReaderSegmentation.ICU)
        val input = snapshot.fields()
        // A worker must use its durable input rather than a later global selection of Nano.
        val resumed = ExportRenderConfig.fromInput(language, input::get)
        assertEquals(snapshot, resumed)
        assertEquals(SpeechModel.MINI, resumed.voice.model)
        assertEquals(SpeechModel.MINI.revision, input["modelRevision"])
    }

    @Test
    fun oldQueuedWorkDefaultsToNano() {
        val legacy = mapOf("voice" to nano.id, "pacing" to PausePacing.SHORT.name)
        val resumed = ExportRenderConfig.fromInput(language, legacy::get)
        assertEquals(nano, resumed.voice)
        assertEquals(PausePacing.SHORT, resumed.pacing)
        assertEquals(ReaderSegmentation.ICU, resumed.segmentation)
    }

    @Test
    fun mismatchedModelRevisionOrVoiceIsRejectedRatherThanChangingQueuedAudio() {
        val input = ExportRenderConfig(mini, PausePacing.NORMAL, ReaderSegmentation.ICU).fields()
        assertThrows(IllegalArgumentException::class.java) {
            ExportRenderConfig.fromInput(language, (input + ("modelRevision" to "different"))::get)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExportRenderConfig.fromInput(language, (input + ("voice" to nano.id))::get)
        }
    }

    @Test
    fun checkpointResumesOnlyAnIdenticalSynthesisConfiguration() {
        val config = ExportRenderConfig(mini, PausePacing.NORMAL, ReaderSegmentation.ICU)
        val cursor = ExportCursor(2, 24000L)
        val saved = cursor.encode(config)
        assertEquals(cursor, ExportCursor.resume(saved, config, 3))
        assertEquals(ExportCursor(), ExportCursor.resume(saved, config.copy(voice = nano), 3))
        assertEquals(ExportCursor(), ExportCursor.resume(saved.put("modelRevision", "old"), config, 3))
    }

    @Test
    fun zeroAudioAfterSilentSourceBlocksCanResumeButAudioBeforeFirstBlockCannot() {
        val config = ExportRenderConfig(mini, PausePacing.NORMAL, ReaderSegmentation.ICU)
        val silent = ExportCursor(2, 0)
        assertEquals(silent, ExportCursor.resume(silent.encode(config), config, 3))
        assertThrows(IllegalArgumentException::class.java) {
            ExportCursor.resume(ExportCursor(0, 2).encode(config), config, 3)
        }
    }

    @Test
    fun legacyCheckpointRestartsFromZeroInsteadOfAppendingUnknownRendering() {
        val old = JSONObject().put("version", 2).put("next", 1).put("bytes", 24000L)
        val config = ExportRenderConfig(nano, PausePacing.NORMAL, ReaderSegmentation.ICU)
        assertEquals(ExportCursor(), ExportCursor.resume(old, config, 3))
    }
}
