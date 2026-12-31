package org.beuke.localreader

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.io.Closeable
import kotlin.math.roundToLong

/** A section's location in the UTF-8 body and in its legacy UTF-16 text representation. */
data class DocumentSection(
    val title: String,
    val charStart: Int,
    val charLength: Int,
    val byteStart: Long,
    val byteLength: Int,
    val words: Int = 0,
)

/** Append one bounded page or chapter to a private file; never accumulate the whole book. */
internal class DocumentWriter(private val file: File) : Closeable {
    companion object {
        const val MAX_SECTION_CHARS = 16_384
        private const val MAX_SECTIONS = 10_000
        private const val MAX_SECTION_TITLE = 512
        private const val LANGUAGE_SAMPLE = 4096
        private const val SECONDS_PER_MINUTE = 60.0
    }

    private val output = file.outputStream().buffered()
    private val entries = mutableListOf<DocumentSection>()
    private var chars = 0
    private var bytes = 0L
    private val sample = StringBuilder()
    private val wordPattern = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:[’'‐‑-][\\p{L}\\p{M}\\p{N}]*)*+")

    /** Bound every random-access section to 16,384 UTF-16 characters, keeping natural breaks. */
    fun append(title: String, raw: String) {
        val text = raw.trim()
        if (text.isBlank()) return
        var position = 0
        var part = 1
        while (position < text.length) {
            var end = minOf(text.length, position + MAX_SECTION_CHARS)
            if (end < text.length) {
                val whitespace = text.lastIndexOf(' ', end - 1)
                if (whitespace > position + MAX_SECTION_CHARS / 2) end = whitespace + 1
                else if (text[end].isLowSurrogate()) end--
            }
            appendPart(if (part == 1) title else "$title (part $part)", text.substring(position, end), part == 1)
            position = end
            part++
        }
    }

    private fun appendPart(title: String, text: String, newChapter: Boolean) {
        require(entries.size < MAX_SECTIONS) { "Too many document sections" }
        val separator = if (chars == 0 || !newChapter) "" else "\n\n"
        if (chars + separator.length + text.length > ReadingPlan.MAX_TEXT)
            throw IOException("Book text exceeds the two-million-character limit")
        output.write(separator.toByteArray(Charsets.UTF_8))
        chars += separator.length
        bytes += separator.length
        val encoded = text.toByteArray(Charsets.UTF_8)
        val words = wordPattern.findAll(text).count()
        entries.add(DocumentSection(title.take(MAX_SECTION_TITLE), chars, text.length, bytes, encoded.size, words))
        output.write(encoded)
        chars += text.length
        bytes += encoded.size
        sample.append(text.take((LANGUAGE_SAMPLE - sample.length).coerceAtLeast(0)))
    }

    /** Finish a staged document. Compatibility tests may materialize its limited body. */
    fun result(title: String, language: VoiceLanguage?, materialize: Boolean): ImportedArticle {
        output.flush()
        if (entries.isEmpty()) throw IOException("No readable text")
        val detected = language ?: VoiceLanguage.detect(sample.toString())
        val words = entries.sumOf { it.words }
        return ImportedArticle(
            title, if (materialize) file.readText() else "",
            detected,
            sections = entries.toList(),
            stagedBody = if (materialize) null else file,
            estimatedDuration = if (words == 0) 0 else
                (words * SECONDS_PER_MINUTE / detected.wpm).roundToLong().coerceAtLeast(1),
        )
    }

    override fun close() = output.close()
}

private const val UTF8_MAX_BYTES_PER_CHAR = 4

/** Read one recorded UTF-8 section without decoding unrelated chapters. */
internal fun readDocumentSection(file: File, entry: DocumentSection): String {
    require(entry.charLength in 1..DocumentWriter.MAX_SECTION_CHARS)
    require(entry.byteStart >= 0 && entry.byteLength in 1..DocumentWriter.MAX_SECTION_CHARS * UTF8_MAX_BYTES_PER_CHAR)
    require(entry.byteStart <= file.length() - entry.byteLength)
    return RandomAccessFile(file, "r").use {
        it.seek(entry.byteStart)
        ByteArray(entry.byteLength).also(it::readFully).toString(Charsets.UTF_8)
    }
}
