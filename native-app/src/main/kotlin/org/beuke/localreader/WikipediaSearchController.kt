package org.beuke.localreader

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val WIKIPEDIA_MIN_QUERY = 3
internal const val WIKIPEDIA_MAX_QUERY = 200
internal const val WIKIPEDIA_RESULT_LIMIT = 3
private const val SEARCH_DEBOUNCE_MS = 300L

/** Only the title, optional description, and canonical article URL are retained. */
internal data class WikipediaSuggestion(val title: String, val description: String?, val url: String)

internal sealed interface WikipediaSearchResult {
    data object ShortQuery : WikipediaSearchResult
    data object Loading : WikipediaSearchResult
    data object Failed : WikipediaSearchResult
    data class Matches(val suggestions: List<WikipediaSuggestion>) : WikipediaSearchResult
}

/** Ephemeral dialog state. The query and results are never written to app storage. */
internal data class WikipediaSearchState(
    val language: VoiceLanguage,
    val query: String = "",
    val result: WikipediaSearchResult = WikipediaSearchResult.ShortQuery,
)

/** Start with the device language when preferred, otherwise a preferred or supported fallback. */
internal fun defaultWikipediaLanguage(locale: Locale, preferred: Set<VoiceLanguage>): VoiceLanguage {
    val device = VoiceLanguage.fromTag(locale.language)
    return if (preferred.isEmpty() || device in preferred) device
    else VoiceLanguage.entries.first { it in preferred }
}

/**
 * Main-thread-owned autocomplete for one dialog. Each edit clears the previous results,
 * cancels any in-flight call, and schedules a single debounced lookup.
 */
internal class WikipediaSearchController(
    private val scope: CoroutineScope,
    initialLanguage: VoiceLanguage,
    private val lookup: suspend (VoiceLanguage, String) -> List<WikipediaSuggestion>,
) {
    private val current = MutableStateFlow(WikipediaSearchState(initialLanguage))
    val state = current.asStateFlow()
    private var job: Job? = null

    /** Bound pasted input as well as ordinary typing; the request uses trimmed text. */
    fun changeQuery(query: String) {
        val bounded = query.take(WIKIPEDIA_MAX_QUERY)
        if (bounded != current.value.query) schedule(current.value.copy(query = bounded))
    }

    /** Re-query the explicitly selected Wikipedia edition, never an inferred remote host. */
    fun changeLanguage(language: VoiceLanguage) {
        if (language != current.value.language) schedule(current.value.copy(language = language))
    }

    /** Retry a failed lookup without asking the user to re-enter the query. */
    fun retry() = schedule(current.value)

    private fun schedule(next: WikipediaSearchState) {
        job?.cancel()
        val query = next.query.trim()
        if (query.codePointCount(0, query.length) < WIKIPEDIA_MIN_QUERY) {
            current.value = next.copy(result = WikipediaSearchResult.ShortQuery)
            return
        }
        current.value = next.copy(result = WikipediaSearchResult.Loading)
        job = scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            try {
                val matches = lookup(next.language, query).take(WIKIPEDIA_RESULT_LIMIT)
                ensureActive()
                current.value = next.copy(result = WikipediaSearchResult.Matches(matches))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                ensureActive()
                current.value = next.copy(result = WikipediaSearchResult.Failed)
            }
        }
    }
}
