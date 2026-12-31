package org.beuke.localreader

/** A bounded visual snapshot; complete transcript remains owned by the activity. */
internal data class TranscriptionState(
    val busy: Boolean = false,
    val recording: Boolean = false,
    val status: String = "Choose an audio file or record speech.",
    val preview: String = "",
    val characters: Int = 0,
)
