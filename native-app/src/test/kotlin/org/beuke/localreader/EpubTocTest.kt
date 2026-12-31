package org.beuke.localreader

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.*
import org.junit.Test

class EpubTocTest {
    @Test
    fun multipleChaptersInOneSpineItem() {
        val opf = Jsoup.parse(
            """<package><manifest><item id="nav" href="toc.xhtml" properties="nav"/></manifest><spine/></package>""",
            "", Parser.xmlParser(),
        )
        val nav = """<nav epub:type="toc"><a href="part.xhtml#first">First</a>
            <a href="part.xhtml#second">Second</a></nav>"""
        val toc = epubToc(opf, URI("https://epub.invalid/OEBPS/book.opf")) { nav }
        val html = Jsoup.parse("""<section id="first"><h1>One</h1><p>First contents.</p></section>
            <a id="second"></a><p>Second contents.</p>""")
        val sections = epubSections(html.body(), toc.getValue("OEBPS/part.xhtml"), "Book")
        assertEquals(listOf("First", "Second"), sections.map { it.first })
        assertEquals("One\n\nFirst contents.", sections.first().second)
        assertEquals("Second contents.", sections.last().second)
    }

    @Test
    fun nestedNcxLinksResolveRelativeToNavigationFile() {
        val opf = Jsoup.parse("""<package><manifest><item id="n" href="nav/toc.ncx"
            media-type="application/x-dtbncx+xml"/></manifest><spine toc="n"/></package>""", "", Parser.xmlParser())
        val ncx = """<ncx><navMap><navPoint><navLabel><text>First</text></navLabel>
            <content src="../part.xhtml#first"/><navPoint><navLabel><text>Nested</text></navLabel>
            <content src="../part.xhtml#second"/></navPoint></navPoint></navMap></ncx>"""
        val toc = epubToc(opf, URI("https://epub.invalid/OEBPS/book.opf")) { ncx }
        assertEquals(mapOf("first" to "First", "second" to "Nested"), toc["OEBPS/part.xhtml"])
    }
    @Test
    fun missingOptionalNavFallsBackToNcx() {
        val opf = Jsoup.parse("""<package><manifest>
            <item id="nav" href="missing.xhtml" properties="nav"/>
            <item id="n" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
            </manifest><spine toc="n"/></package>""", "", Parser.xmlParser())
        val toc = epubToc(opf, URI("https://epub.invalid/book.opf")) { path ->
            if (path == "missing.xhtml") throw java.io.IOException("Not found")
            """<ncx><navMap><navPoint><navLabel><text>Chapter</text></navLabel>
            <content src="part.xhtml"/></navPoint></navMap></ncx>"""
        }
        assertEquals(mapOf("" to "Chapter"), toc["part.xhtml"])
    }

}
