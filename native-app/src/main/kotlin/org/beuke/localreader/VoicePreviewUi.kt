package org.beuke.localreader

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Cancel transient speech on backgrounding, menu dismissal, or activity recreation. */
@Composable
internal fun rememberVoicePreview(): VoicePreviewController {
    val app = LocalContext.current.graph
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val preview = remember(app, scope) { VoicePreviewController(scope, app.voicePreviewAudio::play) }
    DisposableEffect(owner, preview) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) preview.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            preview.stop()
        }
    }
    return preview
}

/** Separate audition button: selecting a voice and previewing it are intentionally distinct. */
@Composable
internal fun VoiceSampleButton(voice: Voice, state: VoicePreviewState, onSample: (Voice) -> Unit) {
    val active = (state as? VoicePreviewState.Active)?.voice == voice
    TextButton(onClick = { onSample(voice) }, modifier = Modifier.testTag("VoiceSample:${voice.id}")) {
        Text(if (active) "Stop sample" else "Play sample")
    }
}

@Composable
internal fun VoiceSampleError(state: VoicePreviewState) {
    if (state is VoicePreviewState.Failed)
        Text(state.message, color = MaterialTheme.colorScheme.error)
}
