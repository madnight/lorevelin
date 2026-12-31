package org.beuke.localreader

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DocumentWriterTest {
    @Test
    fun writesLongBookAndSeeksIndividualUtf8Sections() {
        val file = File.createTempFile("book-body", ".txt")
        try {
            val result = DocumentWriter(file).use { writer ->
                repeat(1000) { writer.append("Chapter $it", "Über seven bridges. ".repeat(50)) }
                writer.result("Test book", VoiceLanguage.GERMAN, false)
            }
            assertEquals("", result.text)
            assertEquals(1000, result.sections.size)
            assertSame(file, result.stagedBody)
            assertEquals("Über seven bridges. ".repeat(50).trim(), readDocumentSection(file, result.sections.last()))
            assertTrue(result.sections.last().byteStart > 900000)
            assertTrue(result.sections.last().charStart < result.sections.last().byteStart)
        } finally { file.delete() }
    }
    @Test
    fun splitsOversizedChapterWithoutLosingCharacters() {
        val file = File.createTempFile("chapter", ".txt")
        try {
            val text = "Über bridges. 😀 ".repeat(6000).trim()
            val result = DocumentWriter(file).use { writer ->
                writer.append("Chapter", text)
                writer.result("Book", VoiceLanguage.GERMAN, false)
            }
            assertTrue(result.sections.size > 1)
            assertTrue(result.sections.all { it.charLength <= DocumentWriter.MAX_SECTION_CHARS })
            assertEquals(text, result.sections.joinToString("") { readDocumentSection(file, it) })
        } finally { file.delete() }
    }

}
