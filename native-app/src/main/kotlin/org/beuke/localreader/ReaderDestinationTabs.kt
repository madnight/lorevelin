package org.beuke.localreader

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/** Primary destinations share the same tab row; article import remains a separate action. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderDestinationTabs(transcribing: Boolean, onLibrary: () -> Unit, onTranscribe: () -> Unit) {
    SecondaryTabRow(selectedTabIndex = if (transcribing) 1 else 0) {
        Tab(selected = !transcribing, onClick = onLibrary,
            modifier = Modifier.testTag("LibraryTab"), text = { Text("Library") })
        Tab(selected = transcribing, onClick = onTranscribe,
            modifier = Modifier.testTag("TranscribeTab"), text = { Text("Transcribe") })
    }
}
