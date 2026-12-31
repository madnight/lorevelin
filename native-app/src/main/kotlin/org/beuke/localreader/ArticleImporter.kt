package org.beuke.localreader

import java.io.ByteArrayOutputStream
import java.io.IOException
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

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
        "script,style,noscript,svg,iframe,canvas,form,button,nav,header,footer,aside,figure,table,math,.mwe-math-element,[role=navigation],[hidden],[aria-hidden=true],.reference,.references,.reflist,.mw-ref,.mw-editsection,.mw-editsection-like,.mw-cite-backlink,.mw-jump-link,.hatnote,.infobox,.navbox,.vertical-navbox,.sidebar,.metadata,.ambox,.sistersitebox,.portal,.authority-control,.shortdescription,.mw-empty-elt,.toc,#toc,.thumb,.gallery,.noprint,.printfooter,.catlinks,.advertisement,.ads,.social-share,.cookie-banner,.related-posts,.comments,sup:has(a[href^=#cite_note]),sup[typeof=mw:Extension/ref],span[typeof=mw:Extension/ref]"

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
        val body =
            if (wiki) {
                val root = doc.selectFirst(
                    "#mw-content-text .mw-parser-output,.mw-parser-output,#mw-content-text,main"
                ) ?: doc.body()
                root.clone().also { it.select(clutter).remove() }
            } else {
                val cleaned = doc.body().clone().also {
                    it.select("$clutter,$ordinaryClutter").remove()
                }
                ArticleProse.select(cleaned)
            }
        val title =
            clean(
                if (wiki) {
                    doc.selectFirst("h1#firstHeading,h1.mw-first-heading,article h1,main h1")?.text()
                        ?: doc.title()
                } else {
                    body.selectFirst("h1")?.text()
                        ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                            ?.takeIf(String::isNotBlank)
                        ?: doc.title().takeIf(String::isNotBlank)
                        ?: doc.selectFirst("h1")?.text().orEmpty()
                }
            ).ifBlank { url }
        val result = StringBuilder()
        val blocks = setOf("p", "li", "blockquote", "dd")
        for (element in body.select("h1,h2,h3,h4,h5,h6,p,li,blockquote,dd")) {
            if (
                generateSequence(element.parent()) { it.parent() }
                    .takeWhile { it != body }
                    .any { it.tagName() in blocks }
            )
                continue
            val content = clean(element.text())
            if (content.isBlank() || content.equals(title, true)) continue
            if (!wiki && ArticleProse.isLinkDense(element, content.length)) continue
            val tag = element.tagName()
            // Only top-level backmatter headings end extraction; nested prose sections may share
            // their names.
            if (wiki && tag == "h2" && content.lowercase(Locale.ROOT).trimEnd(':', '.') in tails)
                break
            val text =
                if (tag.startsWith("h")) content.trimEnd('.', ':', '!', '?') + "." else content
            if (result.length + text.length + 2 > ReadingPlan.MAX_TEXT)
                throw IOException("Article exceeds text limit")
            if (result.isNotEmpty()) result.append("\n\n")
            result.append(text)
        }
        val text = result.toString()
        if (text.length < 30) throw IOException("No readable article text found")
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

    /**
     * Reject local, private, multicast and other unsupported network addresses before connecting.
     */
    fun isPublic(ip: InetAddress): Boolean {
        if (
            ip.isAnyLocalAddress ||
                ip.isLoopbackAddress ||
                ip.isLinkLocalAddress ||
                ip.isSiteLocalAddress ||
                ip.isMulticastAddress
        )
            return false
        val b = ip.address.map { it.toInt() and 255 }
        return if (b.size == 4) !(b[0] == 0 || b[0] == 100 && b[1] in 64..127 || b[0] >= 224)
        else b.size == 16 && (b[0] and 0xfe) != 0xfc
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
            repeat(6) {
                require(
                    url.isHttps &&
                        url.port == 443 &&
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
                                if (it.code in 300..399 && redirect != null) {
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
                                    val buffer = ByteArray(32768)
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
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        }
                    }
                }
            )
        }
    }
}
