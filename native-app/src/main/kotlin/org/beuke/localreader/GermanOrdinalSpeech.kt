package org.beuke.localreader

import java.util.Locale

private const val CONTEXT_LENGTH = 32
private const val TENS = 10
private val monthNames = listOf(
    "Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August",
    "September", "Oktober", "November", "Dezember",
)
private val smallOrdinals = listOf(
    "", "erst", "zweit", "dritt", "viert", "fünft", "sechst", "siebt", "acht", "neunt",
    "zehnt", "elft", "zwölft", "dreizehnt", "vierzehnt", "fünfzehnt", "sechzehnt",
    "siebzehnt", "achtzehnt", "neunzehnt",
)
private val units = listOf("", "ein", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun")
private val tens = listOf(
    "", "", "zwanzig", "dreißig", "vierzig", "fünfzig", "sechzig", "siebzig", "achtzig", "neunzig",
)
private val lastWord = Regex("\\p{L}+\\h*$")
private val weakEn = setOf("am", "vom", "zum", "zur", "beim", "im", "ins", "ans", "aufs",
    "dem", "den", "des", "einem", "einen", "einer", "eines")
private val dative = setOf("ab", "seit", "nach", "vor", "zwischen")
private val nounEndings = mapOf(
    "Kapitel" to "es", "Abschnitt" to "er", "Jahrhundert" to "es", "Weltkrieg" to "er",
    "Platz" to "er", "Quartal" to "es", "Bundesliga" to "e", "Stock" to "er", "Stockwerk" to "es",
    "Ausgabe" to "e", "Auflage" to "e", "Stufe" to "e", "Rang" to "er",
)

/**
 * Expand unambiguous German calendar and ordinal notation only for synthesis. eSpeak otherwise
 * often treats the ordinal dot before a capitalized month as a sentence end and says a cardinal.
 */
internal fun normalizeGermanOrdinals(text: String): String {
    val numeric = germanNumericDate.replace(text) { match ->
        val (dayNumber, monthNumber, year) = match.destructured
        val day = ordinal(dayNumber.toInt(), ending(text, match.range.first, "er"))
        val month = monthNames[monthNumber.toInt() - 1]
        "$day $month $year"
    }
    val calendar = germanCalendar.replace(numeric) { match -> calendarWords(numeric, match) }
    return germanOrdinal.replace(calendar) { match ->
        val (number, noun) = match.destructured
        val suffix = ending(calendar, match.range.first, nounEndings.getValue(noun))
        "${ordinal(number.toInt(), suffix)} $noun"
    }
}

/** Preserve a coordinated or ranged day expression, sharing the same grammatical ending. */
private fun calendarWords(text: String, match: MatchResult): String {
    val suffix = ending(text, match.range.first, "er")
    val (firstDay, conjunction, lastDay) = match.destructured
    val month = match.groupValues.last()
    val first = ordinal(firstDay.toInt(), suffix)
    if (conjunction.isEmpty()) return "$first $month"
    val last = ordinal(lastDay.toInt(), suffix)
    val spokenConjunction = if (conjunction.equals("und", ignoreCase = true)) "und" else "bis"
    return "$first $spokenConjunction $last $month"
}

/** Infer common written article/preposition endings; use the noun's strong ending otherwise. */
private fun ending(text: String, start: Int, strong: String): String {
    val before = text.substring((start - CONTEXT_LENGTH).coerceAtLeast(0), start)
    val previous = lastWord.find(before)?.value?.trim()?.lowercase(Locale.GERMAN)
    return when {
        previous in weakEn -> "en"
        previous == "der" -> if (strong == "e") "en" else "e"
        previous in setOf("die", "das", "eine") -> "e"
        previous in dative -> if (strong == "e") "er" else "em"
        previous == "für" && strong == "er" -> "en"
        else -> strong
    }
}

/** Render the supported ordinal stems 1–99, including irregular German small numbers. */
private fun ordinal(number: Int, suffix: String): String {
    val stem = if (number < smallOrdinals.size) smallOrdinals[number] else {
        val unit = number % TENS
        val prefix = if (unit == 0) "" else "${units[unit]}und"
        "$prefix${tens[number / TENS]}st"
    }
    return stem + suffix
}
