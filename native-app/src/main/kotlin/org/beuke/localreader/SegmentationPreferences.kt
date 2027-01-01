package org.beuke.localreader

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Persist an explicit opt-in independently of default system TTS and voice choices. */
internal object SegmentationPreferences {
    private const val KEY = "reader-segmentation"
    private fun store(context: Context) = context.getSharedPreferences("speech-settings", Context.MODE_PRIVATE)
    fun get(context: Context): ReaderSegmentation = ReaderSegmentation.decode(store(context).getString(KEY, null))
    fun set(context: Context, mode: ReaderSegmentation) { store(context).edit().putString(KEY, mode.name).apply() }
}

/** Explain the experimental local mode and preserve the ordinary default explicitly. */
@Composable
internal fun ReaderSegmentationCard() {
    val app = LocalContext.current.graph
    val mode by app.readerSegmentation.collectAsStateWithLifecycle()
    OriginalCard(Modifier.testTag("ReaderSegmentationSettings")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("Neural sentence detection (optional)", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            Switch(checked = mode == ReaderSegmentation.SAT, onCheckedChange = {
                app.setReaderSegmentation(if (it) ReaderSegmentation.SAT else ReaderSegmentation.ICU)
            }, modifier = Modifier.testTag("NeuralSentenceDetection"))
        }
        Text("SaT detects sentence endings offline using a larger local model. " +
            "It can use more memory; ICU is used automatically if unavailable. " +
            "Applies to newly opened articles and exports, not Android system text-to-speech.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
