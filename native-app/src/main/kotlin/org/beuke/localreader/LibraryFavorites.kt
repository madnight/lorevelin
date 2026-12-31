package org.beuke.localreader

internal const val LIBRARY_IN_PROGRESS = 1
internal const val LIBRARY_COMPLETED = 2
internal const val LIBRARY_FAVORITES = 3

/** Filter library records and pin favorites first, retaining insertion order inside each group. */
internal fun libraryArticles(articles: List<Article>, filter: Int): List<Article> =
    articles.filter {
        when (filter) {
            LIBRARY_IN_PROGRESS -> !it.complete
            LIBRARY_COMPLETED -> it.complete
            LIBRARY_FAVORITES -> it.favorite
            else -> true
        }
    }.sortedByDescending(Article::favorite)
