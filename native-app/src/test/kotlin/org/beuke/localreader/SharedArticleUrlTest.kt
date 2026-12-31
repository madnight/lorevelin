package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class SharedArticleUrlTest {
    @Test
    fun recognizesStandaloneLinkOrTitleAndLinkButNotNotes() {
        val url = "https://example.org/article"
        assertEquals(url, sharedArticleUrl(url))
        assertEquals(url, sharedArticleUrl("A title\n$url"))
        assertNull(sharedArticleUrl("Read $url"))
        assertNull(sharedArticleUrl("https://user:pass@example.org/article"))
        assertNull(sharedArticleUrl("Title\n$url\nMore text"))
    }
}
