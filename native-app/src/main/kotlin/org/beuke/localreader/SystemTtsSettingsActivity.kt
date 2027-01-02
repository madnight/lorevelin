package org.beuke.localreader

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.media3.common.util.UnstableApi

/** Opens the shared voice preferences from Android TTS or the Lorevelin library. */
@UnstableApi
class SystemTtsSettingsActivity : ComponentActivity() {
    /** Use the reader's theme and system-bar contrast without exposing library contents. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            LorevelinTheme(dark) { VoiceSettingsScreen(onDone = ::finish) }
        }
    }
}
