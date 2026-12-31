package org.beuke.localreader

import android.content.Context

/** Device-local global pacing preference shared by all synthesis entry points. */
internal object PausePreferences {
    const val KEY = "pause-pacing"
    fun store(context: Context) = context.getSharedPreferences("speech-settings", Context.MODE_PRIVATE)

    /** Read safely; invalid or missing stored values preserve the old behavior. */
    fun get(context: Context): PausePacing = PausePacing.decode(store(context).getString(KEY, null))

    /** Save immediately in process and asynchronously on disk. */
    fun set(context: Context, pacing: PausePacing) {
        store(context).edit().putString(KEY, pacing.name).apply()
    }
}
