package org.beuke.localreader

/** Two fully bundled CPU engines; the model revision is part of every rendered-audio identity. */
enum class SpeechModel(val tag: String, val title: String, val revision: String, val assetDirectory: String) {
    NANO("nano", "Kitten Nano", "0843ae614780b04e4260c91b601e374c4b81250d", "nano/model"),
    MINI("mini", "Kitten Mini", "8e89ae2a718ee4bb893c67d67657e520e6112faf", "nano/model/mini");

    /** The Mini graph is shared between all languages; Nano uses one graph per language. */
    fun graphPath(language: VoiceLanguage): String = when (this) {
        NANO -> "$assetDirectory/kitten_tts_2_nano_${language.tag}_int4.onnx"
        MINI -> "$assetDirectory/kitten_tts_2_mini_int4.onnx"
    }

    fun voicePackPath(language: VoiceLanguage) = "$assetDirectory/voices_${language.tag}.npz"
    val vocabPath get() = "$assetDirectory/vocab.json"

    /** Every name comes from the actual pinned language archive, not from the other model. */
    fun voices(language: VoiceLanguage): List<String> = when (this) {
        NANO -> language.voices
        MINI -> miniVoices.getValue(language)
    }

    companion object {
        /** Unknown or missing persisted choices keep Nano as the compatibility default. */
        fun decode(value: String?): SpeechModel = entries.firstOrNull {
            it.name.equals(value, ignoreCase = true)
        } ?: NANO

        private val shared = listOf("Eleanor", "Martha", "Serena", "Iris", "Grace", "Edith", "Diana", "Otis", "Vincent")
        private val miniVoices = mapOf(
            VoiceLanguage.ENGLISH to shared + listOf("Max", "Danny"),
            VoiceLanguage.GERMAN to listOf("Lena", "Greta", "Jonas", "Felix") + shared,
            VoiceLanguage.SPANISH to listOf("Lucia", "Carmen", "Javier", "Diego") + shared,
            VoiceLanguage.ITALIAN to listOf("Giulia", "Chiara", "Marco", "Luca") + shared,
            VoiceLanguage.PORTUGUESE to listOf("Beatriz", "Camila", "Rafael", "Thiago") + shared,
            VoiceLanguage.RUSSIAN to listOf("Anastasia", "Natasha", "Dmitri", "Ivan") + shared,
            VoiceLanguage.HINDI to listOf("Priya", "Ananya", "Arjun", "Vikram"),
            VoiceLanguage.FRENCH to listOf(
                "Camille", "Chloe", "Manon", "Louis", "Antoine", "Julien", "Mathis", "Etienne",
            ),
        )
    }
}
