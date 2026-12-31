package org.beuke.localreader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

private const val BAR_WIDTH_RATIO = 0.65f

/** A bounded live waveform; exact silence is drawn as a centered horizontal line. */
@Composable
internal fun MicrophoneWaveform(levels: StateFlow<List<Float>>) {
    val history by levels.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val description = if (history.lastOrNull()?.let { it > 0f } == true)
        "Microphone input: audio detected" else "Microphone input: quiet"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceVariant,
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("MicrophoneWaveform").semantics { contentDescription = description }
        ) {
            val center = size.height / 2f
            val step = size.width / history.size.coerceAtLeast(1)
            drawLine(colors.outlineVariant, Offset(0f, center), Offset(size.width, center), 1.dp.toPx())
            history.forEachIndexed { index, level ->
                val amplitude = level * center
                val x = index * step + step / 2f
                if (amplitude > 0f) drawLine(
                    colors.primary, Offset(x, center - amplitude), Offset(x, center + amplitude),
                    strokeWidth = step * BAR_WIDTH_RATIO, cap = StrokeCap.Round,
                )
            }
        }
    }
}
