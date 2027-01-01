package org.beuke.localreader

import android.content.Context
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice as AndroidVoice
import java.util.Locale

/** Maps Android's ISO-639-2 language arguments to the installed Nano voice packs. */
internal object SystemTtsVoices {
    private val locales = mapOf(
        VoiceLanguage.ENGLISH to Locale.US,
        VoiceLanguage.GERMAN to Locale.GERMANY,
        VoiceLanguage.SPANISH to Locale.forLanguageTag("es-ES"),
        VoiceLanguage.ITALIAN to Locale.ITALY,
        VoiceLanguage.PORTUGUESE to Locale.forLanguageTag("pt-BR"),
        VoiceLanguage.RUSSIAN to Locale.forLanguageTag("ru-RU"),
        VoiceLanguage.HINDI to Locale.forLanguageTag("hi-IN"),
        VoiceLanguage.FRENCH to Locale.FRANCE,
    )

    /** Accept either the platform's ISO-3 code or the ordinary ISO-2 language tag. */
    fun language(code: String?): VoiceLanguage? =
        locales.entries.firstOrNull { (_, locale) ->
            locale.language.equals(code, true) || locale.getISO3Language().equals(code, true)
        }?.key

    /** Return the actual locale of the bundled voice, not an unsupported regional variant. */
    fun locale(language: VoiceLanguage): Locale = locales.getValue(language)

    /** Report language-only support if another country or variant is requested. */
    fun availability(code: String?, country: String?, variant: String?): Int {
        val language = language(code) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val locale = locale(language)
        val sameCountry = locale.country.equals(country, true) || locale.getISO3Country().equals(country, true)
        return if (sameCountry && variant.isNullOrEmpty()) TextToSpeech.LANG_COUNTRY_AVAILABLE
        else TextToSpeech.LANG_AVAILABLE
    }

    /** Advertise only truly bundled voices; no network or data download is required. */
    fun all(): List<AndroidVoice> = VoiceLanguage.entries.flatMap { language ->
        language.voices.map { name ->
            AndroidVoice(
                language.voice(name), locale(language), AndroidVoice.QUALITY_HIGH,
                AndroidVoice.LATENCY_NORMAL, false, emptySet(),
            )
        }
    }

    /** Reject unknown IDs instead of silently substituting another language or voice. */
    fun resolve(id: String?): Voice? = VoiceLanguage.entries.firstNotNullOfOrNull { language ->
        language.voices.firstOrNull { language.voice(it) == id }?.let { Voice(language, it) }
    }

    /** Read the user's shared per-language default while preserving explicit client selections. */
    fun default(context: Context, language: VoiceLanguage): Voice {
        val preferred = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(language.tag, null)
        return resolve(preferred)?.takeIf { it.language == language }
            ?: Voice(language, language.voices.first())
    }

    /** Persist only a validated voice identifier, never the text spoken by other apps. */
    fun setDefault(context: Context, voice: Voice) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(voice.language.tag, voice.id).apply()
    }

    /** Resolve explicit client voices first; otherwise use the requested language's default. */
    fun requested(context: Context, request: SynthesisRequest): Voice? {
        val name = request.voiceName
        if (!name.isNullOrBlank()) return resolve(name)
        return language(request.language)?.let { default(context, it) }
    }

    /** Legacy CHECK_TTS_DATA locale IDs expected by Android's Settings app. */
    fun installedLocales(): ArrayList<String> = ArrayList(locales.values.map {
        "${it.getISO3Language()}-${it.getISO3Country()}"
    })

    private const val PREFERENCES = "system-tts-voices-v1"
}
