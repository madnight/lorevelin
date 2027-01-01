package org.beuke.localreader

import android.content.Context

/** Reader-only menu preferences never disable a supported synthesis language. */
internal object ReaderVoicePreferences {
    private const val FILE = "reader-voice-preferences-v1"
    private const val LANGUAGES = "preferred-languages"

    /** Absent settings keep all bundled languages visible; saved tags are validated on read. */
    fun preferredLanguages(context: Context): Set<VoiceLanguage> {
        val tags = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(LANGUAGES, null)
        return VoiceLanguage.entries.filter { tags == null || it.tag in tags }.toSet()
    }

    /** Persist only language tags, independently of article contents and system TTS availability. */
    fun setPreferredLanguages(context: Context, languages: Set<VoiceLanguage>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putStringSet(LANGUAGES, languages.map { it.tag }.toSet()).apply()
    }
}
