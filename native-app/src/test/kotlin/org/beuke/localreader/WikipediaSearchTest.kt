package org.beuke.localreader

import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WikipediaSearchTest {
    private val english = VoiceLanguage.ENGLISH
    private val german = VoiceLanguage.GERMAN
    private val caesar = WikipediaSuggestion(
        "Julius Caesar", "Roman general", "https://en.wikipedia.org/wiki/Julius_Caesar",
    )

    @Test
    fun shortQueriesAreLocalAndOnlyLatestDebouncedQueryIsSent() = runTest {
        val requests = mutableListOf<String>()
        val search = WikipediaSearchController(this, english) { _, query ->
            requests += query
            listOf(caesar)
        }
        search.changeQuery(" C ")
        advanceTimeBy(1000)
        search.changeQuery("Ca")
        advanceTimeBy(1000)
        assertTrue(requests.isEmpty())
        assertEquals(WikipediaSearchResult.ShortQuery, search.state.value.result)

        search.changeQuery("Cae")
        advanceTimeBy(200)
        search.changeQuery("Caesar ")
        advanceTimeBy(299)
        assertTrue(requests.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("Caesar"), requests)
        assertEquals(WikipediaSearchResult.Matches(listOf(caesar)), search.state.value.result)
    }

    @Test
    fun staleResultsCannotReplaceNewLanguageOrQuery() = runTest {
        val germanResult = WikipediaSuggestion(
            "Gaius Iulius Caesar", null, "https://de.wikipedia.org/wiki/Gaius_Iulius_Caesar",
        )
        val search = WikipediaSearchController(this, english) { language, _ ->
            if (language == english) {
                // Simulate a response that has already started and cannot promptly stop.
                withContext(NonCancellable) { delay(1000); listOf(caesar) }
            } else listOf(germanResult)
        }
        search.changeQuery("Caesar")
        advanceTimeBy(301)
        search.changeLanguage(german)
        assertEquals(WikipediaSearchResult.Loading, search.state.value.result)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(WikipediaSearchResult.Matches(listOf(germanResult)), search.state.value.result)
        advanceTimeBy(1000)
        assertEquals(WikipediaSearchResult.Matches(listOf(germanResult)), search.state.value.result)

        search.changeQuery("Ca")
        assertEquals(WikipediaSearchResult.ShortQuery, search.state.value.result)
    }

    @Test
    fun errorsAreRecoverableAndNoMoreThanThreeSuggestionsAreDisplayed() = runTest {
        var requests = 0
        val matches = List(4) { caesar.copy(title = "Match ${it + 1}") }
        val search = WikipediaSearchController(this, english) { _, _ ->
            if (++requests == 1) throw IOException("offline")
            matches
        }
        search.changeQuery("Caesar")
        advanceTimeBy(300)
        runCurrent()
        assertEquals(WikipediaSearchResult.Failed, search.state.value.result)
        search.retry()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(WikipediaSearchResult.Matches(matches.take(3)), search.state.value.result)
    }

    @Test
    fun defaultWikipediaLanguageRespectsDeviceAndReaderPreference() {
        assertEquals(german, defaultWikipediaLanguage(Locale.GERMAN, setOf(english, german)))
        assertEquals(german, defaultWikipediaLanguage(Locale.ENGLISH, setOf(german)))
        assertEquals(english, defaultWikipediaLanguage(Locale.JAPANESE, emptySet()))
    }

    @Test
    fun fixedWikipediaHostQueryAndCanonicalEncodedArticleUrl() = runTest {
        val observed = AtomicReference<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            observed.set(request)
            response(
                request,
                200,
                """{"pages":[{"key":"München_(Stadt)","title":"München","description":"Stadt in Bayern"},
                    {"key":"Test_#_A","title":"Test","description":null},
                    {"key":"Dritter_Artikel","title":"Dritter"},
                    {"key":"Vierter_Artikel","title":"Vierter"}]}""".trimIndent(),
            )
        }.build()
        val suggestions = WikipediaSearchClient(client).lookup(german, "München & Umgebung")
        val request = observed.get()
        assertEquals("https", request.url.scheme)
        assertEquals("de.wikipedia.org", request.url.host)
        assertEquals("/w/rest.php/v1/search/title", request.url.encodedPath)
        assertEquals("München & Umgebung", request.url.queryParameter("q"))
        assertEquals("3", request.url.queryParameter("limit"))
        assertNull(request.header("Cookie"))
        assertEquals(listOf("München", "Test", "Dritter"), suggestions.map { it.title })
        assertEquals("Stadt in Bayern", suggestions[0].description)
        assertEquals("https://de.wikipedia.org/wiki/M%C3%BCnchen_(Stadt)", suggestions[0].url)
        assertEquals(null, suggestions[1].url.toHttpUrl().fragment)
        assertEquals(listOf("wiki", "Test_#_A"), suggestions[1].url.toHttpUrl().pathSegments)
        assertNull(suggestions[1].description)
    }

    @Test
    fun emptyMatchesAndMalformedOrOversizedResponsesRemainDistinct() = runTest {
        val fixtures = listOf(
            200 to """{"pages":[]}""",
            200 to "not JSON",
            429 to """{"error":"Too many requests"}""",
            200 to "x".repeat(300 * 1024),
        )
        var index = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (code, body) = fixtures[index++]
            response(chain.request(), code, body)
        }.build()
        val search = WikipediaSearchClient(client)
        assertEquals(emptyList<WikipediaSuggestion>(), search.lookup(english, "Caesar"))
        repeat(3) {
            val result = runCatching { search.lookup(english, "Caesar") }
            assertTrue(result.exceptionOrNull() is IOException)
        }
    }

    private fun response(request: Request, code: Int, json: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Test response")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()
}
