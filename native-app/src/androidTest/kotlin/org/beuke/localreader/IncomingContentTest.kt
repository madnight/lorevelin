package org.beuke.localreader

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IncomingContentTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val uri = Uri.parse("content://example.documents/item/7")

    @Test
    fun selectedUrlIsLiteralAndNeverAnImportRequest() {
        val selected = Intent(Intent.ACTION_PROCESS_TEXT)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, "https://example.org/private")
        val content = parseIncomingContent(context, selected)
        assertEquals(IncomingContent.Text("https://example.org/private", false), content)
    }

    @Test
    fun ordinarySharedTextRetainsExplicitUrlImportOption() {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://example.org/article")
        assertEquals(IncomingContent.Text("https://example.org/article", true), parseIncomingContent(context, send))
    }

    @Test
    fun supportedDocumentMimesRequireExplicitReadGrant() {
        val supported = listOf(
            "application/pdf", "application/epub+zip", "text/plain", "text/html",
            "application/xhtml+xml", "text/markdown",
        )
        for (mime in supported) {
            val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            assertTrue(parseIncomingContent(intent) { true } is IncomingContent.Rejected)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertEquals(IncomingContent.Document(uri, mime), parseIncomingContent(intent) { true })
            assertTrue(parseIncomingContent(intent) { false } is IncomingContent.Rejected)
            // A forged intent flag is not an operating-system URI grant.
            assertTrue(parseIncomingContent(context, intent) is IncomingContent.Rejected)
        }
    }

    @Test
    fun viewAndClipDataRouteOneGrantedDocumentOnly() {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(IncomingContent.Document(uri, "application/pdf"), parseIncomingContent(view) { true })

        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .apply { clipData = ClipData.newRawUri("Document", uri) }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(IncomingContent.Document(uri, "text/plain"), parseIncomingContent(send) { true })
        send.clipData?.addItem(ClipData.Item(Uri.parse("content://example.documents/item/8")))
        assertTrue(parseIncomingContent(send) { true } is IncomingContent.Rejected)
    }

    @Test
    fun invalidSchemesUnsupportedTypesBlankOrOversizedSelectionAreRejected() {
        for (value in listOf("file:///data/private.pdf", "https://example.org/a.pdf", "content:///missing-authority")) {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(value), "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertTrue(parseIncomingContent(view) { true } is IncomingContent.Rejected)
        }
        val invalid = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertTrue(parseIncomingContent(invalid) { true } is IncomingContent.Rejected)
        for (value in listOf("   ", "a".repeat(MAX_SELECTED_TEXT + 1))) {
            val selection = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                .putExtra(Intent.EXTRA_PROCESS_TEXT, value)
            assertTrue(parseIncomingContent(context, selection) is IncomingContent.Rejected)
        }
    }
}
