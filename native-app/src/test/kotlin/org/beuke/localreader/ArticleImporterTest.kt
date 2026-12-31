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
             <h2>$heading<span class="mw-editsection">edit</span></h2>
             <ul><li>Tail link must not be narrated.</li></ul></div></main></html>"""
            val a = ArticleImporter.extract(html, "https://$language.wikipedia.org/wiki/Test")
            assertTrue(a.text.contains("Final body paragraph should be preserved."))
            assertTrue(a.text.contains("nested heading belongs"))
            assertFalse(a.text.contains("Tail link"))
            assertFalse(a.text.contains("[1]"))
        }
    }

    @Test
    fun ordinaryArticlePrefersNestedProseOverEarlierLinkHeavyArticle() {
        val linkNoise = (1..25).joinToString(" ") {
            "<a href='/story/$it'>Sponsored headline and unrelated links number $it</a>"
        }
        val html = """
            <html lang="en"><title>Useful article</title><body>
              <article><h1>Unrelated promotional feed</h1><p>$linkNoise</p></article>
              <div id="layout"><div class="content">
                <h1>Useful article</h1>
                <section><p>This is the opening paragraph of a real article with useful background information and a <a href="/reference">short inline source</a>.</p></section>
                <section><h2>Second section</h2><p>The author explains the evidence in a second substantial paragraph, including details that must not disappear during extraction.</p></section>
                <div class="related-posts"><p>Promoted recommendation should be excluded.</p></div>
              </div></div>
            </body></html>
        """.trimIndent()
        val article = ArticleImporter.extract(html, "https://example.org/article")
        assertEquals("Useful article", article.title)
        assertTrue(article.text.contains("opening paragraph"))
        assertTrue(article.text.contains("short inline source"))
        assertTrue(article.text.contains("Second section."))
        assertTrue(article.text.contains("second substantial paragraph"))
        assertFalse(article.text.contains("Sponsored headline"))
        assertFalse(article.text.contains("Promoted recommendation"))
    }

    @Test
    fun ordinaryArticleRemovesDenseLinkListsButKeepsInlineLinks() {
        val html = """
            <html lang="en"><main><h1>Local reporting</h1>
                <p>A detailed investigation provides useful new information for interested readers, and it includes an <a href="/archive">archival reference</a>.</p>
                <p>The follow-up paragraph is deliberately substantial so the article stays intact after removing the distracting navigation.</p>
                <ul><li><a href="/one">Trending stories and unrelated headlines of the day</a></li>
                <li><a href="/two">Popular content and promotional recommendations</a></li></ul>
                <p>Readers should be able to hear this closing paragraph after the non-article material is omitted.</p>
            </main></html>
        """.trimIndent()
        val article = ArticleImporter.extract(html, "https://example.org/report")
        assertTrue(article.text.contains("archival reference"))
        assertTrue(article.text.contains("closing paragraph"))
        assertFalse(article.text.contains("Trending stories"))
        assertFalse(article.text.contains("Popular content"))
    }

    @Test
    fun ordinaryShortArticleStillReadable() {
        val article = ArticleImporter.extract(
            "<main><h1>Brief</h1><p>A short but complete sentence worth reading.</p></main>",
            "https://example.org/brief",
        )
        assertEquals("Brief", article.title)
        assertEquals("A short but complete sentence worth reading.", article.text)
    }

    @Test
    fun firstBlockUsesTheEntireTextLimitWithoutAPhantomSeparator() {
        val text = "a".repeat(ReadingPlan.MAX_TEXT)
        val url = "https://en.wikipedia.org/wiki/Test"
        assertEquals(text, ArticleImporter.extract("<p>$text</p>", url).text)
        assertThrows(java.io.IOException::class.java) {
            ArticleImporter.extract("<p>${text}b</p>", url)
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
                "fdff::1",
                "100.64.0.1",
                "100.127.255.255",
                "240.0.0.1",
            )) {
            assertFalse(ip, ArticleImporter.isPublic(java.net.InetAddress.getByName(ip)))
        }
        for (ip in listOf("8.8.8.8", "100.63.255.255", "100.128.0.0", "2001:4860:4860::8888")) {
            assertTrue(ip, ArticleImporter.isPublic(java.net.InetAddress.getByName(ip)))
        }
    }
}
