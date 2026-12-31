package org.beuke.localreader

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech

/** Respond to Android's voice-data check without requesting downloads or storage permissions. */
class SystemTtsDataActivity : Activity() {
    /** All model and speaker data is bundled inside the APK. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(
            TextToSpeech.Engine.CHECK_VOICE_DATA_PASS,
            Intent().putStringArrayListExtra(
                TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, SystemTtsVoices.installedLocales(),
            ).putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, arrayListOf()),
        )
        finish()
    }
}
