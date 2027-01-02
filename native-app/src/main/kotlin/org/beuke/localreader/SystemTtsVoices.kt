package org.beuke.localreader

import android.content.Context
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice as AndroidVoice
import java.util.Locale

/** Maps Android's ISO-639-2 language arguments to the both installed model families. */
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

    /** Advertise every explicitly selectable offline voice with its stable model-specific identifier. */
    fun all(): List<AndroidVoice> = SpeechModel.entries.flatMap { model ->
        VoiceLanguage.entries.flatMap { language ->
            model.voices(language).map { name ->
                AndroidVoice(
                    Voice(language, name, model).id, locale(language), AndroidVoice.QUALITY_HIGH,
                    AndroidVoice.LATENCY_NORMAL, false, emptySet(),
                )
            }
        }
    }

    /** Reject unknown IDs without substituting a voice or model the client did not request. */
    fun resolve(id: String?): Voice? = Voice.parse(id)

    /** Per-model defaults preserve the original Nano preference keys across app upgrades. */
    private fun preferenceKey(model: SpeechModel, language: VoiceLanguage) =
        if (model == SpeechModel.NANO) language.tag else "${model.tag}:${language.tag}"

    /** Read a validated voice for this language and the selected model, without altering another model. */
    fun default(
        context: Context, language: VoiceLanguage, model: SpeechModel = SpeechModelPreferences.get(context),
    ): Voice {
        val key = preferenceKey(model, language)
        val preferred = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).all[key] as? String
        return resolve(preferred)?.takeIf { it.language == language && it.model == model }
            ?: Voice(language, model.voices(language).first(), model)
    }

    /** Persist only a validated voice identifier under its own model's preference key. */
    fun setDefault(context: Context, voice: Voice) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(preferenceKey(voice.model, voice.language), voice.id).apply()
    }

    /** Honor explicit named platform voices; otherwise snapshot the selected model and language default. */
    fun requested(
        context: Context, request: SynthesisRequest, model: SpeechModel = SpeechModelPreferences.get(context),
    ): Voice? {
        val name = request.voiceName
        if (!name.isNullOrBlank()) return resolve(name)
        return language(request.language)?.let { default(context, it, model) }
    }

    /** Legacy CHECK_TTS_DATA locale IDs expected by Android's Settings app. */
    fun installedLocales(): ArrayList<String> = ArrayList(locales.values.map {
        "${it.getISO3Language()}-${it.getISO3Country()}"
    })

    private const val PREFERENCES = "system-tts-voices-v1"
}
