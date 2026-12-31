package org.beuke.localreader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Original, short phrases in the actual language of each bundled voice. */
internal fun voiceSample(language: VoiceLanguage) = when (language) {
    VoiceLanguage.ENGLISH -> "The forest is quiet this morning, and the sunlight touches the leaves."
    VoiceLanguage.GERMAN -> "Der Wald ist heute Morgen ruhig, und das Sonnenlicht fällt auf die Blätter."
    VoiceLanguage.SPANISH -> "El bosque está tranquilo esta mañana y la luz del sol ilumina las hojas."
    VoiceLanguage.ITALIAN -> "Il bosco è tranquillo questa mattina e la luce del sole illumina le foglie."
    VoiceLanguage.PORTUGUESE -> "A floresta está tranquila esta manhã, e a luz do sol ilumina as folhas."
    VoiceLanguage.RUSSIAN -> "Сегодня утром в лесу тихо, и солнечный свет освещает листья."
    VoiceLanguage.HINDI -> "आज सुबह जंगल शांत है और सूरज की रोशनी पत्तों पर पड़ रही है।"
    VoiceLanguage.FRENCH -> "La forêt est calme ce matin et la lumière du soleil éclaire les feuilles."
}

internal sealed interface VoicePreviewState {
    data object Idle : VoicePreviewState
    data class Active(val voice: Voice) : VoicePreviewState
    data class Failed(val message: String) : VoicePreviewState
}

/** Own a screen-local preview request, independently of article and system-voice selection. */
internal class VoicePreviewController(
    private val scope: CoroutineScope,
    private val play: suspend (Voice) -> Unit,
) {
    private val mutable = MutableStateFlow<VoicePreviewState>(VoicePreviewState.Idle)
    val state = mutable.asStateFlow()
    private val serial = Mutex()
    private var generation = 0L
    private var job: Job? = null

    /** Replace a sample, or stop when the same voice is tapped again; never overlap playback. */
    fun toggle(voice: Voice) {
        val wasActive = (mutable.value as? VoicePreviewState.Active)?.voice == voice
        stop()
        if (wasActive) return
        val request = generation
        mutable.value = VoicePreviewState.Active(voice)
        job = scope.launch {
            try {
                serial.withLock { play(voice) }
                if (request == generation) mutable.value = VoicePreviewState.Idle
            } catch (e: CancellationException) {
                if (request == generation) mutable.value = VoicePreviewState.Idle
                throw e
            } catch (e: PreviewUnavailableException) {
                if (request == generation) mutable.value = VoicePreviewState.Failed(e.message.orEmpty())
            } catch (_: LinkageError) {
                fail(request)
            } catch (_: Exception) {
                fail(request)
            }
        }
    }

    /** Invalidate pending callbacks before cancellation, including cancellation during cleanup. */
    fun stop() {
        generation++
        job?.cancel()
        job = null
        mutable.value = VoicePreviewState.Idle
    }

    private fun fail(request: Long) {
        if (request == generation) mutable.value = VoicePreviewState.Failed("Could not play sample. Try again.")
    }
}

internal class PreviewUnavailableException(message: String) : java.io.IOException(message)
