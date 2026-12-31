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
            articleTitle(title, text),
            language,
            url,
            estimatedSeconds(text, language),
            voice,
            progress,
            complete,
        )
    }
}

private fun JsonReader.stringOrEmpty(): String =
    if (peek() == JsonToken.NULL) {
        nextNull()
        ""
    } else nextString()

/** Ignore a mistyped optional field, retaining the default or a preceding valid value. */
private inline fun JsonReader.readIf(type: JsonToken, read: () -> Unit) {
    if (peek() == type) read() else skipValue()
}

/** Consumes exactly one object, ignoring unknown fields without materializing their values. */
internal fun readLegacyEntry(reader: JsonReader): LegacyEntry {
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
        "text" -> text = reader.stringOrEmpty()
        "title" -> title = reader.stringOrEmpty()
        "lang" -> tag = reader.stringOrEmpty()
        "url" -> url = reader.stringOrEmpty().takeIf(String::isNotBlank)
        "voice" -> voice = reader.stringOrEmpty().ifBlank { "auto" }
        "complete" -> reader.readIf(JsonToken.BOOLEAN) { complete = reader.nextBoolean() }
        "progressEstimate" -> reader.readIf(JsonToken.NUMBER) { progressEstimate = reader.nextDouble() }
        "index" -> reader.readIf(JsonToken.NUMBER) { index = reader.nextInt() }
        "fraction" -> reader.readIf(JsonToken.NUMBER) { fraction = reader.nextDouble() }
        else -> reader.skipValue()
    }
    reader.endObject()
    return LegacyEntry(text, title, tag, url, voice, complete, progressEstimate, index, fraction)
}
