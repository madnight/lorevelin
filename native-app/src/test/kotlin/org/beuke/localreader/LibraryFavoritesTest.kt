package org.beuke.localreader

import org.junit.Assert.*
import org.junit.Test

class LibraryFavoritesTest {
    private fun article(id: String, favorite: Boolean = false, complete: Boolean = false) =
        Article(id, id, VoiceLanguage.ENGLISH, null, 30, complete = complete, favorite = favorite)

    @Test
    fun favoritesArePinnedStablyAndFilterDoesNotAlterCompletion() {
        val records = listOf(
            article("new"), article("favorite-old", true),
            article("finished", complete = true), article("favorite-done", true, true),
            article("old"),
        )
        assertEquals(listOf("favorite-old", "favorite-done", "new", "finished", "old"),
            libraryArticles(records, 0).map(Article::id))
        assertEquals(listOf("favorite-old", "new", "old"), libraryArticles(records, 1).map(Article::id))
        assertEquals(listOf("favorite-done", "finished"), libraryArticles(records, 2).map(Article::id))
        assertEquals(listOf("favorite-old", "favorite-done"), libraryArticles(records, 3).map(Article::id))
        assertEquals(listOf("new", "favorite-old", "finished", "favorite-done", "old"), records.map(Article::id))
    }
}
