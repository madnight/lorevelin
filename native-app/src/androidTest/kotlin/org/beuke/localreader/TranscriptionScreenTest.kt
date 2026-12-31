package org.beuke.localreader

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class TranscriptionScreenTest {
    @get:Rule val compose = createAndroidComposeRule<TranscriptionActivity>()

    /** Opening the screen does not initiate capture or automatically save anything. */
    @Test
    fun transcriptionRequiresAnExplicitRecordOrFileAction() {
        compose.onNodeWithText("Transcribe audio").assertIsDisplayed()
        compose.onNodeWithText("Record speech").assertIsEnabled()
        compose.onNodeWithText("Choose audio file").assertIsEnabled()
        compose.onNodeWithText("Save to library").assertDoesNotExist()
        compose.onNodeWithText("Automatic language").performClick()
        compose.onNodeWithText("German").performClick()
        compose.onNodeWithText("German").assertIsDisplayed()
        compose.onNodeWithText("Stop recording").assertDoesNotExist()
    }
}
