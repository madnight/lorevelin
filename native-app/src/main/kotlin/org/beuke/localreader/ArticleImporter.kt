package org.beuke.localreader

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Immutable extracted content before publication to the local library. */
data class ImportedArticle(
    val title: String,
    val text: String,
    val language: VoiceLanguage,
    val url: String? = null,
    val sections: List<DocumentSection> = emptyList(),
    val stagedBody: java.io.File? = null,
    val estimatedDuration: Long? = null,
)

/**
 * HTTPS fetching and readable article extraction with bounded input and private-network
 * restrictions.
 */
object ArticleImporter {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_REQUESTS = 6
    private const val RESPONSE_BUFFER_BYTES = 32 * 1024
    private val redirectCodes = 300..399
    private val proseBlocks = setOf("p", "li", "blockquote", "dd")
    private const val SHARED_NETWORK = 100
    private val sharedSubnets = 64..127
    private const val IPV4_MULTICAST_START = 224
    private val uniqueLocalPrefixes = 0xfc..0xfd
    private val tails =
        setOf(
            "references",
            "notes",
            "citations",
            "footnotes",
            "bibliography",
            "further reading",
            "external links",
            "see also",
            "sources",
            "literatur",
            "einzelnachweise",
            "anmerkungen",
            "quellen",
            "weblinks",
            "siehe auch",
            "referencias",
            "bibliografía",
            "enlaces externos",
            "véase también",
            "notas",
            "notes et références",
            "articles connexes",
            "liens externes",
            "bibliographie",
            "voir aussi",
            "ver também",
            "referências",
            "ligações externas",
            "bibliografia",
            "notas e referências",
            "voci correlate",
            "altri progetti",
            "collegamenti esterni",
            "note",
            "bibliografia",
            "см. также",
            "примечания",
            "литература",
            "ссылки",
            "источники",
            "सन्दर्भ",
            "संदर्भ",
            "इन्हें भी देखें",
            "बाहरी कड़ियाँ",
            "बाहरी कड़ियां",
        )
    private const val clutter =
        "script,style,noscript,svg,iframe,canvas,form,button,nav,header,footer,aside,figure,table,math," +
            ".mwe-math-element,[role=navigation],[hidden],[aria-hidden=true],.reference,.references,.reflist," +
            ".mw-ref,.mw-editsection,.mw-editsection-like,.mw-cite-backlink,.mw-jump-link,.hatnote,.infobox," +
            ".navbox,.vertical-navbox,.sidebar,.metadata,.ambox,.sistersitebox,.portal,.authority-control," +
            ".shortdescription,.mw-empty-elt,.toc,#toc,.thumb,.gallery,.noprint,.printfooter,.catlinks," +
            ".advertisement,.ads,.social-share,.cookie-banner,.related-posts,.comments,sup:has(a[href^=#cite_note])," +
            "sup[typeof=mw:Extension/ref],span[typeof=mw:Extension/ref]"

    private const val ordinaryClutter =
        "[role=banner],[role=contentinfo],[role=complementary],[role=search]," +
            ".related-content,.recommended-posts,.recommendations,.newsletter-signup," +
            ".cookie-consent,.pagination,.share-buttons"

    /** Normalize prose and remove citation markers and invisible formatting characters. */
    private fun clean(value: String) =
        value
            .replace(
                Regex(
                    "\\[(?:\\d+(?:\\s*[,–-]\\s*\\d+)*+|citation needed|edit|bearbeiten|beleg benötigt)]",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            )
            .replace(Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    /**
     * Extract readable prose from HTML, dropping navigation, references and nested duplicate
     * blocks.
     */
    fun extract(html: String, url: String): ImportedArticle {
        val doc = Jsoup.parse(html, url)
        val host = URI(url).host.orEmpty().lowercase(Locale.ROOT)
        val wiki = host == "wikipedia.org" || host.endsWith(".wikipedia.org")
        val body = articleBody(doc, wiki)
        val title = clean(articleTitle(doc, body, wiki)).ifBlank { url }
        val text = extractText(body, title, wiki)
        if (text.length < ArticleProse.MIN_PROSE_LENGTH) throw IOException("No readable article text found")
        val tag =
            doc.selectFirst("html")?.attr("lang").orEmpty().ifBlank {
                if (wiki) host.substringBefore('.') else ""
            }
        return ImportedArticle(
            title,
            text,
            if (tag.isBlank()) VoiceLanguage.detect(text) else VoiceLanguage.fromTag(tag),
            url,
        )
    }

    private fun articleBody(doc: Document, wiki: Boolean): Element {
        if (wiki) {
            val root = doc.selectFirst(
                "#mw-content-text .mw-parser-output,.mw-parser-output,#mw-content-text,main"
            ) ?: doc.body()
            return root.clone().also { it.select(clutter).remove() }
        }
        val cleaned = doc.body().clone()
        cleaned.select("$clutter,$ordinaryClutter").remove()
        return ArticleProse.select(cleaned)
    }

    private fun articleTitle(doc: Document, body: Element, wiki: Boolean): String =
        if (wiki) {
            doc.selectFirst("h1#firstHeading,h1.mw-first-heading,article h1,main h1")?.text() ?: doc.title()
        } else {
            body.selectFirst("h1")?.text()
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.takeIf(String::isNotBlank)
                ?: doc.title().takeIf(String::isNotBlank)
                ?: doc.selectFirst("h1")?.text().orEmpty()
        }

    private fun extractText(body: Element, title: String, wiki: Boolean): String {
        val result = StringBuilder()
        val blocks = body.select("h1,h2,h3,h4,h5,h6,p,li,blockquote,dd").asSequence()
            .filterNot { element ->
                generateSequence(element.parent()) { it.parent() }.takeWhile { it != body }
                    .any { it.tagName() in proseBlocks }
            }
            .map { it to clean(it.text()) }
            .filterNot { (_, text) -> text.isBlank() || text.equals(title, true) }
            .filterNot { (element, text) -> !wiki && ArticleProse.isLinkDense(element, text.length) }
        for ((element, content) in blocks) {
            val tag = element.tagName()
            // Only top-level backmatter headings end extraction; nested prose sections may share
            // their names.
            if (wiki && tag == "h2" && content.lowercase(Locale.ROOT).trimEnd(':', '.') in tails)
                break
            val text =
                if (tag.startsWith("h")) content.trimEnd('.', ':', '!', '?') + "." else content
            val separator = if (result.isEmpty()) "" else "\n\n"
            if (result.length + separator.length + text.length > ReadingPlan.MAX_TEXT)
                throw IOException("Article exceeds text limit")
            result.append(separator).append(text)
        }
        return result.toString()
    }

    /**
     * Reject local, private, multicast and other unsupported network addresses before connecting.
     */
    fun isPublic(ip: InetAddress): Boolean {
        val local = ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress
        if (local || ip.isMulticastAddress) return false
        val bytes = ip.address
        val first = bytes[0].toUByte().toInt()
        return when (ip) {
            is Inet4Address -> {
                val shared = first == SHARED_NETWORK && bytes[1].toUByte().toInt() in sharedSubnets
                first in 1 until IPV4_MULTICAST_START && !shared
            }
            is Inet6Address -> first !in uniqueLocalPrefixes
            else -> false
        }
    }

    private val client =
        OkHttpClient.Builder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(
                object : Dns {
                    /** Resolve DNS and reject a response containing any nonpublic destination. */
                    override fun lookup(hostname: String): List<InetAddress> {
                        val list = Dns.SYSTEM.lookup(hostname)
                        if (list.isEmpty() || list.any { !isPublic(it) })
                            throw IOException("Private network addresses are not supported")
                        return list
                    }
                }
            )
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(50, TimeUnit.SECONDS)
            .build()

    /** Fetch an HTTPS article with bounded redirects and extract its readable text. */
    suspend fun fetch(
        input: String,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ImportedArticle =
        withContext(dispatcher) {
            var url =
                input.trim().toHttpUrlOrNull() ?: throw IOException("Enter a public HTTPS URL")
            repeat(MAX_REQUESTS) {
                require(
                    url.isHttps &&
                        url.port == HttpUrl.defaultPort("https") &&
                        url.username.isEmpty() &&
                        url.password.isEmpty()
                ) {
                    "Enter a public HTTPS URL"
                }
                val request =
                    Request.Builder()
                        .url(url)
                        .header(
                            "User-Agent",
                            "Lorevelin/0.0.4 (+https://github.com/madnight/lorevelin)",
                        )
                        .header("Accept", "text/html,application/xhtml+xml")
                        .build()
                when (val result = fetchResponse(request)) {
                    is FetchResult.Html -> return@withContext extract(result.body, url.toString())
                    is FetchResult.Redirect ->
                        url = url.resolve(result.location) ?: throw IOException("Invalid redirect")
                }
            }
            throw IOException("Too many redirects")
        }

    private sealed interface FetchResult {
        data class Redirect(val location: String) : FetchResult

        data class Html(val body: String) : FetchResult
    }

    /**
     * Fetch a single response, cancel the call with its coroutine and bound the downloaded body.
     */
    private suspend fun fetchResponse(request: Request): FetchResult {
        val call = client.newCall(request)
        return suspendCancellableCoroutine<FetchResult> { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    /** Propagate a network failure only while the caller remains active. */
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }

                    /**
                     * Read a bounded response and complete the suspended caller with HTML or a
                     * redirect.
                     */
                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use {
                                val redirect = it.header("Location")
                                if (it.code in redirectCodes && redirect != null) {
                                    if (continuation.isActive)
                                        continuation.resume(FetchResult.Redirect(redirect))
                                    return
                                }
                                if (!it.isSuccessful)
                                    throw IOException("Website returned HTTP ${it.code}")
                                val body = it.body ?: throw IOException("Empty response")
                                if (body.contentLength() > MAX_BYTES)
                                    throw IOException("Website response too large")
                                if (body.contentType()?.subtype?.contains("html") == false)
                                    throw IOException("Expected an HTML article")
                                val bytes = ByteArrayOutputStream()
                                body.byteStream().use { stream ->
                                    val buffer = ByteArray(RESPONSE_BUFFER_BYTES)
                                    while (true) {
                                        val n = stream.read(buffer)
                                        if (n < 0) break
                                        if (bytes.size() + n > MAX_BYTES)
                                            throw IOException("Website response too large")
                                        bytes.write(buffer, 0, n)
                                    }
                                }
                                val charset =
                                    body.contentType()?.charset(StandardCharsets.UTF_8)
                                        ?: StandardCharsets.UTF_8
                                if (continuation.isActive)
                                    continuation.resume(
                                        FetchResult.Html(bytes.toString(charset.name()))
                                    )
                            }
                        } catch (e: IOException) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        } catch (e: IllegalArgumentException) {
                            if (continuation.isActive)
                                continuation.resumeWithException(IOException("Invalid response", e))
                        }
                    }
                }
            )
        }
    }
}
