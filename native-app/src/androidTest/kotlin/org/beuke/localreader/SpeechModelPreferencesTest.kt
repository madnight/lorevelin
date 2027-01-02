package org.beuke.localreader

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeechModelPreferencesTest {
    /** Absent or unknown saved model IDs select Nano, and a new context sees a saved Mini choice. */
    @Test
    fun defaultUnknownAndPersistedModel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fileName = "speech-model-test-${System.nanoTime()}"
        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences(fileName, mode)
        }
        // Independent, fresh test store avoids altering real reader preferences.
        try {
            assertEquals(SpeechModel.NANO, SpeechModelPreferences.get(isolated))
            SpeechModelPreferences.set(isolated, SpeechModel.MINI)
            assertEquals(SpeechModel.MINI, SpeechModelPreferences.get(ContextWrapper(isolated)))
            check(SpeechModelPreferences.store(isolated).edit()
                .putString(SpeechModelPreferences.KEY, "unknown").commit())
            assertEquals(SpeechModel.NANO, SpeechModelPreferences.get(isolated))
            check(SpeechModelPreferences.store(isolated).edit()
                .putBoolean(SpeechModelPreferences.KEY, true).commit())
            assertEquals(SpeechModel.NANO, SpeechModelPreferences.get(isolated))
        } finally {
            context.deleteSharedPreferences(fileName)
        }
    }
}
