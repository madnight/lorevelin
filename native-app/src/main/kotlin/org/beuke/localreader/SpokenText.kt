package org.beuke.localreader

import java.text.Normalizer

/**
 * Speech-only rules. Recognition is deliberately conservative; the reader's stored and displayed
 * text is not rewritten. eSpeak interprets decimal/grouping punctuation in the selected
 * language; explicit German calendar and ordinal forms receive speech-only expansion.
 */
internal object SpokenText {
    private val spaces = Regex("[\\p{Zs}\\t\\r\\n]+")
    private val formatting = Regex("[\\u00ad\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val opaque = Regex("(?i)(?:https?://|www[.])[^\\s]+|[\\p{L}\\p{N}._%+-]+@[\\p{L}\\p{N}.-]+[.][\\p{L}]+")
    private val percent = Regex("([\\p{Nd}]+(?:[.,][\\p{Nd}]+)*)\\s*%(?!\\s*\\p{N})")
    private val russianFew = 2..4
    private val temperature = Regex("(?<=\\p{N})\\s*°\\s*([CF])(?!\\p{L})")

    /** Expand unambiguous marks and selected abbreviations only in their own language. */
    fun normalize(text: String, language: VoiceLanguage): String {
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
        val unformatted = formatting.replace(nfc, "").replace('\u0000', ' ').replace('\u200b', ' ')
        val plain = spaces.replace(unformatted, " ").trim()
        return transformProse(plain) { normalizeProse(it, language, speechRules.getValue(language)) }
    }

    /** Do not rewrite parts of a URL or e-mail address as prose. */
    private fun transformProse(text: String, transform: (String) -> String): String = buildString {
        var offset = 0
        for (match in opaque.findAll(text)) {
            append(transform(text.substring(offset, match.range.first)))
            append(match.value)
            offset = match.range.last + 1
        }
        append(transform(text.substring(offset)))
    }

    /** Russian percent inflection follows the last two integer digits, or the decimal form. */
    private fun russianPercent(number: String): String {
        if (number.contains(',')) return "процента"
        val digits = number.filter(Char::isDigit)
        val last = digits.last().digitToInt()
        val previous = digits.dropLast(1).lastOrNull()?.digitToInt() ?: 0
        return when {
            previous == 1 -> "процентов"
            last == 1 -> "процент"
            last in russianFew -> "процента"
            else -> "процентов"
        }
    }

    private fun normalizeProse(text: String, language: VoiceLanguage, rules: SpeechRules): String {
        var result = text.replace('−', '-').replace('‐', '-').replace('‑', '-')
        if (language == VoiceLanguage.GERMAN) result = normalizeGermanOrdinals(result)
        for ((abbreviation, words) in rules.expansions) result = abbreviation.replace(result, words)
        result = percent.replace(result) { match ->
            val number = match.groupValues[1]
            val unit = if (language == VoiceLanguage.RUSSIAN) russianPercent(number) else rules.percent
            "$number $unit"
        }
        result = temperature.replace(result) { match ->
            " ${if (match.groupValues[1] == "C") rules.celsius else rules.fahrenheit}"
        }
        for ((mark, word) in rules.symbols) result = result.replace(mark, " $word ")
        return spaces.replace(result, " ")
    }
}

/** Words for unambiguous mathematical/typographic symbols, and known open abbreviations. */
private class SpeechRules(
    val percent: String,
    val celsius: String,
    val fahrenheit: String,
    val expansions: List<Pair<Regex, String>>,
    val symbols: Map<String, String>,
    val abbreviations: Regex,
)

/** Only expand an entire abbreviation, never a substring of a word. */
private fun expansion(pattern: String, words: String): Pair<Regex, String> =
    Regex("(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) to words

/** The notation for these operators does not depend on decimal conventions. */
private fun math(
    values: List<String>,
): Map<String, String> = listOf("±", "×", "÷", "≤", "≥", "≠").zip(values).toMap()

/** Periods of these titles and abbreviations normally introduce the following word or phrase. */
private fun abbreviations(pattern: String): Regex =
    Regex("(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

private val speechRules = mapOf(
    VoiceLanguage.ENGLISH to SpeechRules(
        "percent", "degrees Celsius", "degrees Fahrenheit",
        listOf(expansion("e[.] ?g[.]", "for example"), expansion("i[.] ?e[.]", "that is")),
        math(
            listOf(
                "plus or minus",
                "times",
                "divided by",
                "less than or equal to",
                "greater than or equal to",
                "not equal to",
            ),
        ),
        abbreviations("Mr[.]|Mrs[.]|Ms[.]|Dr[.]|Prof[.]|e[.] ?g[.]|i[.] ?e[.]|Fig[.]|Eq[.]"),
    ),
    VoiceLanguage.GERMAN to SpeechRules(
        "Prozent", "Grad Celsius", "Grad Fahrenheit",
        listOf(
            expansion("z[.]\\h*B[.]", "zum Beispiel"),
            expansion("d[.]\\h*h[.]", "das heißt"),
            expansion("u[.]\\h*a[.]", "unter anderem"),
            expansion("bzw[.]", "beziehungsweise"),
            expansion("ca[.]", "circa"),
            expansion("Nr[.]", "Nummer"),
            expansion("Abb[.]", "Abbildung"),
            expansion("Abs[.]", "Absatz"),
            expansion("ggf[.]", "gegebenenfalls"),
        ),
        math(
            listOf(
                "plus oder minus",
                "mal",
                "geteilt durch",
                "kleiner oder gleich",
                "größer oder gleich",
                "ungleich",
            ),
        ),
        abbreviations("Dr[.]|Prof[.]|z[.]\\h*B[.]|d[.]\\h*h[.]|u[.]\\h*a[.]|" +
            "bzw[.]|Abb[.]|ca[.]|Nr[.]|Abs[.]|ggf[.]"),
    ),
    VoiceLanguage.SPANISH to SpeechRules(
        "por ciento", "grados Celsius", "grados Fahrenheit",
        listOf(expansion("p[.] ?ej[.]", "por ejemplo")),
        math(
            listOf(
                "más o menos",
                "por",
                "dividido por",
                "menor o igual que",
                "mayor o igual que",
                "distinto de",
            ),
        ),
        abbreviations("Sr[.]|Sra[.]|Dr[.]|Dra[.]|p[.] ?ej[.]|Fig[.]"),
    ),
    VoiceLanguage.ITALIAN to SpeechRules(
        "per cento", "gradi Celsius", "gradi Fahrenheit",
        listOf(expansion("ad es[.]", "ad esempio")),
        math(
            listOf(
                "più o meno",
                "per",
                "diviso per",
                "minore o uguale a",
                "maggiore o uguale a",
                "diverso da",
            ),
        ),
        abbreviations("Sig[.]|Sig[.]ra[.]|Dott[.]|Dott[.]ssa[.]|Prof[.]|ad es[.]|Fig[.]"),
    ),
    VoiceLanguage.PORTUGUESE to SpeechRules(
        "por cento", "graus Celsius", "graus Fahrenheit",
        listOf(expansion("p[.] ?ex[.]", "por exemplo")),
        math(
            listOf(
                "mais ou menos",
                "vezes",
                "dividido por",
                "menor ou igual a",
                "maior ou igual a",
                "diferente de",
            ),
        ),
        abbreviations("Sr[.]|Sra[.]|Dr[.]|Dra[.]|Prof[.]|p[.] ?ex[.]|Fig[.]"),
    ),
    VoiceLanguage.RUSSIAN to SpeechRules(
        "процентов", "градусов Цельсия", "градусов Фаренгейта",
        listOf(expansion("т[.] ?е[.]", "то есть"), expansion("т[.] ?д[.]", "так далее")),
        math(
            listOf(
                "плюс или минус",
                "умножить на",
                "делить на",
                "меньше или равно",
                "больше или равно",
                "не равно",
            ),
        ),
        abbreviations("г[.]|ул[.]|рис[.]|т[.] ?е[.]"),
    ),
    VoiceLanguage.HINDI to SpeechRules(
        "प्रतिशत", "डिग्री सेल्सियस", "डिग्री फ़ारेनहाइट",
        listOf(expansion("उदा[.]", "उदाहरण के लिए")),
        math(
            listOf(
                "धन या ऋण",
                "गुणा",
                "भाग",
                "से कम या बराबर",
                "से अधिक या बराबर",
                "बराबर नहीं",
            ),
        ),
        abbreviations("डॉ[.]|प्रो[.]|उदा[.]"),
    ),
    VoiceLanguage.FRENCH to SpeechRules(
        "pour cent", "degrés Celsius", "degrés Fahrenheit",
        listOf(expansion("p[.] ?ex[.]", "par exemple"), expansion("c[.]-à-d[.]", "c'est-à-dire")),
        math(
            listOf(
                "plus ou moins",
                "fois",
                "divisé par",
                "inférieur ou égal à",
                "supérieur ou égal à",
                "différent de",
            ),
        ),
        abbreviations("M[.]|Mme[.]|Dr[.]|Pr[.]|p[.] ?ex[.]|c[.]-à-d[.]|Fig[.]"),
    ),
)

/** Positions of dots inside known abbreviations; no transformed text enters the reading plan. */
internal fun abbreviationDots(text: String, language: VoiceLanguage): Set<Int> =
    speechRules.getValue(language).abbreviations.findAll(text).flatMap { match ->
        match.value.indices.asSequence().filter { match.value[it] == '.' }.map { match.range.first + it }
    }.toSet()

/** A contiguous run of input, or punctuation that must be passed through as model tokens. */
internal data class PhonemizerPiece(val text: String, val punctuation: Boolean)

/** Keep decimal, grouping and time separators and abbreviated names inside the eSpeak input. */
internal fun phonemizerPieces(text: String, language: VoiceLanguage): List<PhonemizerPiece> {
    val protectedDots = nonTerminalDots(text, language)
    val result = mutableListOf<PhonemizerPiece>()
    var start = 0
    var punctuation = false
    text.forEachIndexed { index, char ->
        val mark = char in ".!?;:,…" && !internalPunctuation(text, index, protectedDots)
        if (index > 0 && mark != punctuation) {
            result.add(PhonemizerPiece(text.substring(start, index), punctuation))
            start = index
        }
        punctuation = mark
    }
    if (start < text.length) result.add(PhonemizerPiece(text.substring(start), punctuation))
    return result
}

/** Decimal separators, times, acronym/host dots and URI schemes are part of the spoken expression. */
private fun internalPunctuation(text: String, index: Int, protectedDots: Set<Int>): Boolean {
    val char = text[index]
    val previous = text.getOrNull(index - 1)
    val next = text.getOrNull(index + 1)
    return index in protectedDots ||
        (char in ".,:" && previous?.isDigit() == true && next?.isDigit() == true) ||
        (char == '.' && previous?.isLetterOrDigit() == true && next?.isLetterOrDigit() == true) ||
        (char == ':' && next == '/')
}
