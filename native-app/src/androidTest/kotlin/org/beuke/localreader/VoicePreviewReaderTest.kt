package org.beuke.localreader

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class VoicePreviewReaderTest {
    @get:Rule val compose = createAndroidComposeRule<ReaderActivity>()

    /** Auditioning another voice must not alter an existing article checkpoint, voice or selection. */
    @Test
    fun readerSampleLeavesArticleCheckpointUntouched() {
        val library = compose.activity.graph.library
        compose.waitUntil(15000) { library.state.value.ready }
        val article = runBlocking {
            val created = library.add(ImportedArticle("Voice audition fixture",
                "The forest is quiet. The sun is rising.", VoiceLanguage.ENGLISH))
            library.checkpoint(created.id, 0.37, activate = false)
            library.state.value.articles.first { it.id == created.id }
        }
        try {
            compose.onNodeWithTag("LibraryList").performScrollToNode(hasText(article.title))
            compose.onNodeWithText(article.title).performClick()
            val label = "${Voice.resolve(article.voice, article.language).name} · English"
            compose.onNodeWithTag("ReaderBody").performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick()
            val sample = compose.onNodeWithTag("VoiceSample:${Voice(VoiceLanguage.ENGLISH, "Martha").id}")
            sample.performClick()
            compose.waitUntil(10000) {
                runCatching { sample.assertTextEquals("Stop sample"); true }.getOrDefault(false)
            }
            sample.performClick()
            compose.waitUntil(10000) {
                runCatching { sample.assertTextEquals("Play sample"); true }.getOrDefault(false)
            }
            assertEquals(article, library.state.value.articles.first { it.id == article.id })
        } finally {
            runBlocking { library.delete(article.id) }
        }
    }
}
