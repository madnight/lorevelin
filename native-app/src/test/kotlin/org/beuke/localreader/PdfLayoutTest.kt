package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class PdfLayoutTest {
    @Test
    fun twoColumnsAndRepeatingMargins() {
        val left = (0..3).map { Glyph(50f, 160f + it*15, 235f, 10f, "Left line ${it+1}.") }
        val right = (0..3).map { Glyph(315f, 160f + it*15, 235f, 10f, "Right line ${it+1}.") }
        val header = Glyph(50f, 12f, 180f, 10f, "Journal title")
        val page = PdfLayout(left + right + header, 600f, 800f)
        val neighbor = PdfLayout(listOf(header), 600f, 800f)
        val text = page.prose(listOf(neighbor))
        assertFalse(text.contains("Journal title"))
        assertTrue(text.indexOf("Left line 4") < text.indexOf("Right line 1"))
    }

    @Test
    fun joinsHyphenatedLine() {
        val page = PdfLayout(listOf(Glyph(50f,100f,150f,12f,"Interfer-"),
            Glyph(50f,116f,150f,12f,"ometry experiments.")),600f,800f)
        assertEquals("Interferometry experiments.", page.prose(emptyList()))
    }
    @Test
    fun pageTurnHyphenation() {
        assertEquals("Interferometry" to "experiments.", joinPageTurn("Interfer-", "ometry experiments."))
        assertEquals("First page." to "Next page.", joinPageTurn("First page.", "Next page."))
    }

}
