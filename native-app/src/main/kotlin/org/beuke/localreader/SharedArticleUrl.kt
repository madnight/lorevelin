package org.beuke.localreader

import java.net.URI

private const val MAX_SHARED_TITLE = 160
private const val MAX_SHARE_LINES = 2

/** Treat a stand-alone HTTPS URL or a short title followed by a URL as a proposed article. */
internal fun sharedArticleUrl(text: String): String? {
    val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).take(MAX_SHARE_LINES + 1).toList()
    if (lines.size !in 1..MAX_SHARE_LINES ||
        (lines.size == MAX_SHARE_LINES && lines.first().length > MAX_SHARED_TITLE)) return null
    val candidate = lines.last()
    val uri = runCatching { URI(candidate) }.getOrNull()
    return candidate.takeIf {
        uri != null && uri.scheme.equals("https", true) && uri.host != null && uri.userInfo == null
    }
}
