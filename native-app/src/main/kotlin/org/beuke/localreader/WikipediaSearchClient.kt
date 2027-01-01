package org.beuke.localreader

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONException
import org.json.JSONObject

/**
 * MediaWiki's REST title-autocomplete endpoint. Requests go only to a supported language edition
 * of Wikipedia over HTTPS; the app sends no cookies, downloads no thumbnails and follows no API
 * redirects. Network calls are cancelled when the owning dialog edits or dismisses its query.
 */
internal class WikipediaSearchClient(private val client: OkHttpClient = defaultClient) {
    /** Execute a single bounded request for the top three title matches. */
    suspend fun lookup(language: VoiceLanguage, query: String): List<WikipediaSuggestion> {
        val text = query.trim()
        if (text.codePointCount(0, text.length) < WIKIPEDIA_MIN_QUERY) return emptyList()
        require(text.length <= WIKIPEDIA_MAX_QUERY)
        val url = wikiUrl(language)
            .addPathSegments("w/rest.php/v1/search/title")
            .addQueryParameter("q", text)
            .addQueryParameter("limit", WIKIPEDIA_RESULT_LIMIT.toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Lorevelin/${BuildConfig.VERSION_NAME} (+https://github.com/madnight/lorevelin)")
            .build()
        return execute(request, language)
    }

    private suspend fun execute(request: Request, language: VoiceLanguage): List<WikipediaSuggestion> =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val matches = response.use { parseResponse(it, language) }
                        if (continuation.isActive) continuation.resume(matches)
                    } catch (e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    } catch (e: JSONException) {
                        if (continuation.isActive)
                            continuation.resumeWithException(IOException("Invalid Wikipedia response", e))
                    }
                }
            })
        }

    /** Parse only distinct valid, ranked page results; ignore untrusted link and image fields. */
    private fun parseResponse(response: Response, language: VoiceLanguage): List<WikipediaSuggestion> {
        if (!response.isSuccessful) throw IOException("Wikipedia returned HTTP ${response.code}")
        val body = response.body ?: throw IOException("Empty Wikipedia response")
        val pages = JSONObject(readBounded(body)).getJSONArray("pages")
        return (0 until pages.length().coerceAtMost(WIKIPEDIA_RESULT_LIMIT))
            .mapNotNull { pages.optJSONObject(it)?.let { page -> suggestion(page, language) } }
            .distinctBy { it.url }
    }

    /** Bound decompressed JSON bytes before parsing, including unknown-length HTTP responses. */
    private fun readBounded(body: ResponseBody): String {
        if (body.contentLength() > MAX_RESPONSE_BYTES) throw IOException("Wikipedia response too large")
        val source = body.source()
        if (source.request(MAX_RESPONSE_BYTES + 1)) throw IOException("Wikipedia response too large")
        return source.readUtf8()
    }

    private fun suggestion(page: JSONObject, language: VoiceLanguage): WikipediaSuggestion? {
        val key = page.opt("key") as? String
        val title = page.opt("title") as? String
        if (key.isNullOrBlank() || key in setOf(".", "..") || title.isNullOrBlank()) return null
        val description = (page.opt("description") as? String)?.takeIf(String::isNotBlank)
        val url = wikiUrl(language).addPathSegment("wiki").addPathSegment(key).build().toString()
        return WikipediaSuggestion(title, description, url)
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 256 * 1024L
        private val defaultClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(object : Dns {
                override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { addresses ->
                    if (addresses.isEmpty() || addresses.any { !ArticleImporter.isPublic(it) })
                        throw IOException("Private network addresses are not supported")
                }
            })
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()

        /** Build URLs from the known enum, not links embedded in the API response. */
        private fun wikiUrl(language: VoiceLanguage) =
            HttpUrl.Builder().scheme("https").host("${language.tag}.wikipedia.org")
    }
}
