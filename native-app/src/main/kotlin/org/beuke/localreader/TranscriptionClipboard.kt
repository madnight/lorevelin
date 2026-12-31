package org.beuke.localreader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/** Copy the full transcript only on request, suppressing sensitive clipboard previews where supported. */
internal fun copyTranscriptToClipboard(context: Context, transcript: String): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    if (transcript.isBlank() || clipboard == null) return false
    return try {
        val clip = ClipData.newPlainText("Lorevelin transcript", transcript)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        true
    } catch (_: RuntimeException) {
        // A very large transcript can exceed Android's clipboard transaction limit.
        // Never silently truncate it, or log private transcript content.
        false
    }
}

/** Report explicit clipboard copying without including transcript text in status or logs. */
internal fun copyTranscriptStatus(context: Context, transcript: String): String =
    if (copyTranscriptToClipboard(context, transcript)) "Copied to clipboard"
    else "Could not copy the full transcript. Use Save to library instead."
