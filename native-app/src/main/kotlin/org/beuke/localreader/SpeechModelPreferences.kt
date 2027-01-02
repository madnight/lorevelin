package org.beuke.localreader

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/** Persist the explicitly selected model. Missing or invalid settings keep Nano as the default. */
internal object SpeechModelPreferences {
    const val KEY = "speech-model"
    fun store(context: Context): SharedPreferences =
        context.getSharedPreferences("speech-settings", Context.MODE_PRIVATE)

    /** Tolerate any unrecognized or invalid stored value without blocking speech. */
    fun get(context: Context): SpeechModel {
        val name = store(context).all[KEY] as? String
        return SpeechModel.decode(name)
    }

    /** Called by the serialized model-switch command after the previous playback is checkpointed. */
    fun set(context: Context, model: SpeechModel) {
        val previous = get(context)
        if (previous != model) {
            val preferences = store(context)
            if (!preferences.edit().putString(KEY, model.name).commit()) {
                // SharedPreferences applies to memory even when a disk commit fails. Roll back the
                // effective choice so this process does not report a model it failed to save.
                preferences.edit().putString(KEY, previous.name).commit()
                error("Could not save speech model")
            }
        }
    }
}

/** React to a successful committed model change in both the settings and retained reader screens. */
@Composable
internal fun rememberSpeechModel(context: Context): State<SpeechModel> {
    val preferences = remember(context) { SpeechModelPreferences.store(context) }
    val model = remember(preferences) { mutableStateOf(SpeechModelPreferences.get(context)) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SpeechModelPreferences.KEY || key == null) {
                model.value = SpeechModelPreferences.get(context)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        model.value = SpeechModelPreferences.get(context)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return model
}
