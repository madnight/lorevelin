package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class ReaderImportDraftTest {
    @Test
    fun keepsLargeTextOutOfEditorAndUrlSubmission() {
        val original = ReaderImportDraft(mode = ReaderImportMode.TEXT)
        val large = "abcd ".repeat(10_001)
        val text = original.edit(large).draft
        assertEquals(large, text.largeText)
        assertEquals("", text.editable)
        assertTrue(text.canSubmit)
        assertEquals("", original.text)

        val url = text.copy(mode = ReaderImportMode.URL)
        assertFalse(url.canSubmit)
        assertNull(url.largeText)
        assertEquals("", url.editable)
        val edited = url.edit("https://en.wikipedia.org/wiki/Rome").draft
        assertTrue(edited.canSubmit)
        assertEquals(large, edited.copy(mode = ReaderImportMode.TEXT).largeText)
    }

    @Test
    fun rejectsOversizeInputWithoutReplacingExistingDraft() {
        val text = ReaderImportDraft(mode = ReaderImportMode.TEXT, text = "Keep this")
        val rejected = text.edit("x".repeat(ReadingPlan.MAX_TEXT + 1))
        assertSame(text, rejected.draft)
        assertNotNull(rejected.error)

        val url = ReaderImportDraft(mode = ReaderImportMode.URL, url = "https://example.org")
        val rejectedUrl = url.edit("x".repeat(4097))
        assertSame(url, rejectedUrl.draft)
        assertNotNull(rejectedUrl.error)
    }

    @Test
    fun sharedTextStartsASeparateDraftAndDoesNotConvertUntrustedShareToUrl() {
        val source = "Rome\nhttps://en.wikipedia.org/wiki/Rome"
        val link = ReaderImportDraft.fromShared(source, allowUrlImport = true)
        assertEquals(ReaderImportMode.URL, link.mode)
        assertEquals("https://en.wikipedia.org/wiki/Rome", link.url)
        assertTrue(link.canSubmit)
        assertEquals("", link.text)
        val plain = ReaderImportDraft.fromShared(source, allowUrlImport = false)
        assertEquals(ReaderImportMode.TEXT, plain.mode)
        assertEquals(source, plain.editable)
        assertEquals("", plain.title)
        assertEquals("", plain.url)
    }

    @Test
    fun onlyOpenInputModesCanSubmitAndCancelClearsTitleAndDraft() {
        val draft = ReaderImportDraft(mode = ReaderImportMode.TEXT, text = "Text", title = "Old")
        assertTrue(draft.canSubmit)
        val chooser = draft.copy(mode = ReaderImportMode.CHOOSE)
        assertFalse(chooser.canSubmit)
        assertFalse(chooser.copy(mode = ReaderImportMode.WIKIPEDIA).canSubmit)
        assertFalse(chooser.copy(mode = null).canSubmit)
        val cancelled = ReaderImportDraft()
        assertEquals("", cancelled.title)
        assertEquals("", cancelled.text)
        assertEquals("", cancelled.url)
        assertFalse(ReaderImportDraft().canSubmit)
    }
}
