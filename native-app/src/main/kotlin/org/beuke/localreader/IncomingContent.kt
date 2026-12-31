package org.beuke.localreader

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import androidx.core.content.IntentCompat
import java.util.Locale

/** Content explicitly delivered by another Android app; never resolves a selected link remotely. */
internal sealed interface IncomingContent {
    data class Text(val value: String, val allowUrlImport: Boolean) : IncomingContent

    data class Document(val uri: Uri, val mimeType: String) : IncomingContent

    data class Rejected(val message: String) : IncomingContent
}

// A text selection is transient speech, not a bulk document import.
internal const val MAX_SELECTED_TEXT = 50_000

private val documentMimes = setOf(
    "application/pdf",
    "application/epub+zip",
    "text/plain",
    "text/html",
    "application/xhtml+xml",
    "text/markdown",
    "text/x-markdown",
    "application/markdown",
)

/** Check the OS-issued URI grant, not merely an untrusted flag supplied by another app. */
internal fun parseIncomingContent(context: Context, intent: Intent?): IncomingContent? =
    parseIncomingContent(intent) { uri ->
        context.checkUriPermission(
            uri,
            Process.myPid(),
            Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
    }

/** Parse an external intent without opening a stream, performing I/O or granting permissions. */
internal fun parseIncomingContent(
    intent: Intent?,
    hasReadGrant: (Uri) -> Boolean,
): IncomingContent? {
    if (intent == null) return null
    return try {
        val mime = intent.type.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> readSelection(intent, mime)
            Intent.ACTION_SEND, Intent.ACTION_VIEW -> readSharedContent(intent, mime, hasReadGrant)
            else -> null
        }
    } catch (_: RuntimeException) {
        // Malformed or unparcelable extras from an external app are invalid input.
        IncomingContent.Rejected("The shared content could not be opened.")
    }
}

/** Read selected text only; an HTTPS-looking selection remains literal speech. */
private fun readSelection(intent: Intent, mime: String): IncomingContent =
    if (mime != "text/plain") IncomingContent.Rejected("Only selected text can be read.")
    else boundedText(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT), MAX_SELECTED_TEXT, false)

/** Keep the original text, including whitespace, but reject empty or oversized input. */
private fun boundedText(
    text: CharSequence?,
    limit: Int,
    allowUrlImport: Boolean,
): IncomingContent = when {
    text == null -> IncomingContent.Rejected("No readable text was provided.")
    text.length > limit -> IncomingContent.Rejected("Shared text exceeds the supported length.")
    text.isBlank() -> IncomingContent.Rejected("No readable text was provided.")
    else -> IncomingContent.Text(text.toString(), allowUrlImport)
}

/** Route one shared file or ordinary shared text; reject unsupported or ambiguous input. */
private fun readSharedContent(
    intent: Intent,
    mime: String,
    hasReadGrant: (Uri) -> Boolean,
): IncomingContent {
    val clip = intent.clipData
    val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    val uris = listOfNotNull(intent.data, stream, clip?.getItemAt(0)?.uri).distinct()
    return when {
        mime !in documentMimes ->
            IncomingContent.Rejected("This document format is not supported.")
        (clip != null && clip.itemCount > 1) || uris.size > 1 ->
            IncomingContent.Rejected("Share one document at a time.")
        intent.hasExtra(Intent.EXTRA_STREAM) && stream == null ->
            IncomingContent.Rejected("The shared file URI is invalid.")
        uris.size == 1 -> readDocument(intent, uris.single(), mime, hasReadGrant)
        intent.action == Intent.ACTION_SEND && mime in setOf("text/plain", "text/html") ->
            readSharedText(intent, mime)
        else -> IncomingContent.Rejected("No shared document was provided.")
    }
}

/** Never coerce a ClipData item to text, which could open an untrusted provider URI. */
private fun readSharedText(intent: Intent, mime: String): IncomingContent {
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.clipData?.getItemAt(0)?.text
    return boundedText(text, ReadingPlan.MAX_TEXT, mime == "text/plain")
}

/** Accept only one content-provider URI with a current read grant issued by Android. */
private fun readDocument(
    intent: Intent,
    uri: Uri,
    mime: String,
    hasReadGrant: (Uri) -> Boolean,
): IncomingContent = when {
    uri.scheme != "content" || uri.authority.isNullOrBlank() ->
        IncomingContent.Rejected("Only shared local document URIs can be opened.")
    intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0 || !hasReadGrant(uri) ->
        IncomingContent.Rejected("The sending app did not grant permission to read the file.")
    else -> IncomingContent.Document(uri, mime)
}
