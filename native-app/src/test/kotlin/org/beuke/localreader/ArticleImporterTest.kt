package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class ArticleImporterTest {
    @Test
    fun longCitationListIsRemovedWithoutLosingProse() {
        val citation = "[1" + ", 2".repeat(20_000) + "]"
        val article =
            ArticleImporter.extract(
                "<p>Useful text before$citation and after a long citation.</p>",
                "https://example.org/",
            )
        assertEquals("Useful text before and after a long citation.", article.text)
    }

    @Test
    fun localizedWikipediaTailOmittedButLastBodyKept() {
        for ((language, heading) in
            mapOf(
                "en" to "References",
                "de" to "Einzelnachweise",
                "pt" to "Ver também",
                "it" to "Voci correlate",
                "ru" to "Примечания",
                "hi" to "सन्दर्भ",
                "fr" to "Notes et références",
            )) {
            val html =
                """<html lang="$language"><h1 id="firstHeading">Title</h1><main><div class="mw-parser-output">
             <p>A sufficiently long section of useful article text.<sup class="reference">[1]</sup></p>
             <h3>$heading</h3><p>This nested heading belongs to a real body section.</p>
             <p>Final body paragraph should be preserved.</p>
             <h2>$heading<span class="mw-editsection">edit</span></h2><ul><li>Tail link must not be narrated.</li></ul></div></main></html>"""
            val a = ArticleImporter.extract(html, "https://$language.wikipedia.org/wiki/Test")
            assertTrue(a.text.contains("Final body paragraph should be preserved."))
            assertTrue(a.text.contains("nested heading belongs"))
            assertFalse(a.text.contains("Tail link"))
            assertFalse(a.text.contains("[1]"))
        }
    }

    @Test
    fun blocksPrivateAddresses() {
        for (ip in
            listOf(
                "127.0.0.1",
                "10.0.0.3",
                "169.254.169.254",
                "192.168.1.1",
                "::1",
                "fc00::1",
                "100.64.0.1",
            )) {
            assertFalse(ip, ArticleImporter.isPublic(java.net.InetAddress.getByName(ip)))
        }
        assertTrue(ArticleImporter.isPublic(java.net.InetAddress.getByName("8.8.8.8")))
    }
}
