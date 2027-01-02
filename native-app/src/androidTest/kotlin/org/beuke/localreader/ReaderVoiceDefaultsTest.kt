package org.beuke.localreader

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderVoiceDefaultsTest {
    @Test
    fun newArticlesUseTheirLanguageDefaultAndExistingArticlesRetainTheirVoice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "voice-defaults-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        val german = VoiceLanguage.GERMAN
        val english = VoiceLanguage.ENGLISH
        val originalGerman = SystemTtsVoices.default(context, german)
        val originalEnglish = SystemTtsVoices.default(context, english)
        try {
            SystemTtsVoices.setDefault(context, Voice(german, "Paul"))
            SystemTtsVoices.setDefault(context, Voice(english, "Martha"))
            val store = LibraryStore(isolated)
            val first = store.add(ImportedArticle("German", "Das ist ein Text.", german, "https://example.org/a"))
            val second = store.add(ImportedArticle("English", "This is a text.", english))
            assertEquals(Voice(german, "Paul").id, first.voice)
            assertEquals(Voice(english, "Martha").id, second.voice)
            store.checkpoint(second.id, .37, voice = Voice(english, "Grace").id)
            SystemTtsVoices.setDefault(context, Voice(german, "Mia"))
            SystemTtsVoices.setDefault(context, Voice(english, "Eleanor"))
            val reopened = LibraryStore(isolated)
            reopened.initialize()
            assertEquals(first.voice, reopened.state.value.articles.first { it.id == first.id }.voice)
            val stored = reopened.state.value.articles.first { it.id == second.id }
            assertEquals(Voice(english, "Grace").id, stored.voice)
            assertEquals(.37, stored.progress, .00001)
            val duplicate = reopened.add(ImportedArticle("German", "New text.", german, first.url))
            assertEquals(first.id, duplicate.id)
            assertEquals(first.voice, duplicate.voice)
            val third = reopened.add(ImportedArticle("New German", "Das ist der neue Text.", german))
            assertEquals(Voice(german, "Mia").id, third.voice)
        } finally {
            SystemTtsVoices.setDefault(context, originalGerman)
            SystemTtsVoices.setDefault(context, originalEnglish)
            root.deleteRecursively()
        }
    }

    @Test
    fun modelSpecificArticleVoicesAndProgressSurviveReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "model-voices-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
        }
        try {
            val store = LibraryStore(isolated)
            val german = VoiceLanguage.GERMAN
            val article = store.add(ImportedArticle("German", "Ein Text.", german))
            val nano = Voice(german, "Paul")
            val mini = Voice(german, "Felix", SpeechModel.MINI)
            store.checkpoint(article.id, .20, voice = nano.id)
            store.checkpoint(article.id, .37, voice = mini.id, model = SpeechModel.MINI)
            val reopened = LibraryStore(isolated)
            reopened.initialize()
            val actual = reopened.state.value.articles.single()
            assertEquals(nano.id, actual.voiceFor(SpeechModel.NANO))
            assertEquals(mini.id, actual.voiceFor(SpeechModel.MINI))
            assertEquals(.37, actual.progress, 0.00001)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun readerLanguagePreferencesPersistAndDoNotLimitDetectedLanguages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ReaderVoicePreferences.preferredLanguages(context)
        try {
            val preferences = setOf(VoiceLanguage.ENGLISH, VoiceLanguage.GERMAN)
            ReaderVoicePreferences.setPreferredLanguages(context, preferences)
            assertEquals(preferences, ReaderVoicePreferences.preferredLanguages(context))
            assertEquals(
                listOf(VoiceLanguage.FRENCH, VoiceLanguage.ENGLISH, VoiceLanguage.GERMAN),
                readerVoiceLanguages(VoiceLanguage.FRENCH, VoiceLanguage.FRENCH, preferences, false),
            )
            assertEquals(VoiceLanguage.entries.toSet(), readerVoiceLanguages(
                VoiceLanguage.FRENCH, VoiceLanguage.GERMAN, preferences, true
            ).toSet())
        } finally {
            ReaderVoicePreferences.setPreferredLanguages(context, original)
        }
    }
}
