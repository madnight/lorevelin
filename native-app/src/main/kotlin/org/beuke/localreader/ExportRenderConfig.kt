package org.beuke.localreader

import org.json.JSONObject

private const val EXPORT_PLAN_VERSION = 3

/** All durable speech settings for one export, independent of later UI preference changes. */
internal data class ExportRenderConfig(
    val voice: Voice,
    val pacing: PausePacing,
    val segmentation: ReaderSegmentation,
) {
    /** Store both the model identity and its exact bundled asset revision in WorkManager input. */
    fun fields(): Map<String, String> = mapOf(
        "voice" to voice.id,
        "model" to voice.model.tag,
        "modelRevision" to voice.model.revision,
        "pacing" to pacing.name,
        "segmentation" to segmentation.name,
    )

    companion object {
        /** Old requests were always Nano. A new request must still identify the exact model and voice. */
        fun fromInput(language: VoiceLanguage, input: (String) -> String?): ExportRenderConfig {
            val modelTag = input("model")
            val revision = input("modelRevision")
            val model = if (modelTag == null && revision == null) SpeechModel.NANO
                else requireNotNull(SpeechModel.entries.firstOrNull { it.tag == modelTag }) {
                    "The export speech model is unavailable"
                }
            val legacy = modelTag == null && revision == null
            require(legacy || revision == model.revision) { "The export speech model has changed; start a new export" }
            val id = input("voice")
            val voice = Voice.resolve(id, language, model)
            require(legacy || voice.id == id) { "The export voice is unavailable; start a new export" }
            return ExportRenderConfig(voice, PausePacing.decode(input("pacing")),
                ReaderSegmentation.decode(input("segmentation")))
        }
    }
}

/** A synced PCM offset together with its next source segment, never an audio identity by itself. */
internal data class ExportCursor(val next: Int = 0, val bytes: Long = 0) {
    /** Attach a durable render identity to each committed audio offset. */
    fun encode(config: ExportRenderConfig): JSONObject = JSONObject().apply {
        put("version", EXPORT_PLAN_VERSION)
        put("next", next)
        put("bytes", bytes)
        config.fields().forEach { (key, value) -> put(key, value) }
    }

    companion object {
        /** Unidentified or changed audio starts from zero; WavWriter truncates before new synthesis. */
        fun resume(saved: JSONObject?, config: ExportRenderConfig, segments: Int): ExportCursor {
            if (saved?.optInt("version") != EXPORT_PLAN_VERSION ||
                !config.fields().all { (key, value) -> saved.optString(key) == value }) return ExportCursor()
            val cursor = ExportCursor(saved.getInt("next"), saved.getLong("bytes"))
            require(cursor.next in 0..segments && cursor.bytes >= 0 && cursor.bytes % Short.SIZE_BYTES == 0L)
            // Advancing over an intentionally silent source block need not append PCM.
            require(cursor.next > 0 || cursor.bytes == 0L) { "Invalid audio export checkpoint" }
            return cursor
        }
    }
}
