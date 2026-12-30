package org.beuke.localreader

import android.util.JsonReader
import android.util.JsonToken
import java.util.UUID

/** Transient fields for one legacy JSON object; never shared or published as application state. */
internal data class LegacyEntry(
    val text: String = "",
    val title: String = "",
    val tag: String = "",
    val url: String? = null,
    val voice: String = "auto",
    val complete: Boolean = false,
    val progressEstimate: Double = Double.NaN,
    val index: Int = 0,
    val fraction: Double = 0.0,
) {
    /**
     * Converts old progress conventions without I/O. Blank bodies occupy their original slot but
     * are skipped.
     */
    fun articleAt(slot: Int): Article? {
        if (text.isBlank()) return null
        require(text.length <= ReadingPlan.MAX_TEXT) {
            "Legacy article exceeds supported size; original library retained"
        }
        val language = if (tag.isBlank()) VoiceLanguage.detect(text) else VoiceLanguage.fromTag(tag)
        val progress =
            when {
                complete -> 1.0
                progressEstimate.isFinite() -> progressEstimate.coerceIn(0.0, 1.0)
                else -> ReadingPlan.create(text, language).progress(Position(index, fraction))
            }
        // Reuse the same body path if the process died before committing the index.
        return Article(
            UUID(0L, slot.toLong()).toString(),
            title.ifBlank { text.take(70) }.take(512),
            language,
            url,
            estimatedSeconds(text, language),
            voice,
            progress,
            complete,
        )
    }
}

/** Consumes exactly one object, ignoring unknown fields without materializing their values. */
internal fun readLegacyEntry(reader: JsonReader): LegacyEntry {
    fun string(): String =
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            ""
        } else reader.nextString()
    var text = ""
    var title = ""
    var tag = ""
    var url: String? = null
    var voice = "auto"
    var complete = false
    var progressEstimate = Double.NaN
    var index = 0
    var fraction = 0.0
    reader.beginObject()
    while (reader.hasNext()) when (reader.nextName()) {
        "text" -> text = string()
        "title" -> title = string()
        "lang" -> tag = string()
        "url" -> url = string().takeIf(String::isNotBlank)
        "voice" -> voice = string().ifBlank { "auto" }
        "complete" ->
            if (reader.peek() == JsonToken.BOOLEAN) complete = reader.nextBoolean()
            else reader.skipValue()
        "progressEstimate" ->
            if (reader.peek() == JsonToken.NUMBER) progressEstimate = reader.nextDouble()
            else reader.skipValue()
        "index" ->
            if (reader.peek() == JsonToken.NUMBER) index = reader.nextInt() else reader.skipValue()
        "fraction" ->
            if (reader.peek() == JsonToken.NUMBER) fraction = reader.nextDouble()
            else reader.skipValue()
        else -> reader.skipValue()
    }
    reader.endObject()
    return LegacyEntry(text, title, tag, url, voice, complete, progressEstimate, index, fraction)
}
