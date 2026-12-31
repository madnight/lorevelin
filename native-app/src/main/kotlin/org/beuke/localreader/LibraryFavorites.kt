package org.beuke.localreader

/** Filter library records and pin favorites first, retaining insertion order inside each group. */
internal fun libraryArticles(articles: List<Article>, filter: Int): List<Article> =
    articles.filter {
        when (filter) {
            1 -> !it.complete
            2 -> it.complete
            3 -> it.favorite
            else -> true
        }
    }.sortedByDescending(Article::favorite)
