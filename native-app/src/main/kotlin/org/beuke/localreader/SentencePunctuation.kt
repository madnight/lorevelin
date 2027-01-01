package org.beuke.localreader

// Only protect ordinals with a recognizable following expression. A number followed by a
// genuine sentence ("Es waren 6. Danach ...") must retain its period.
private const val DAY = "(?:0?[1-9]|[12][0-9]|3[01])"
private const val MONTH_NUMBER = "(?:0?[1-9]|1[0-2])"
private const val MONTH_NAME =
    "(?:Januar|Februar|März|April|Mai|Juni|Juli|August|September|Oktober|November|Dezember|Jänner)"
private const val ORDINAL_NOUN =
    "(?:Kapitel|Abschnitt|Jahrhundert|Weltkrieg|Platz|Quartal|Bundesliga|Stock(?:werk)?|Ausgabe|Auflage|Stufe|Rang)"
internal val germanCalendar = Regex(
    "(?<![\\p{L}\\p{N}])($DAY)[.]\\h*(?:(und|bis|[-–])\\h*($DAY)[.]\\h+)?($MONTH_NAME)(?!\\p{L})",
    RegexOption.IGNORE_CASE,
)
internal val germanNumericDate = Regex(
    "(?<![\\p{L}\\p{N}.])($DAY)[.]\\h*($MONTH_NUMBER)[.]\\h*([12][0-9]{3})(?![0-9]|[.][0-9])",
)
internal val germanOrdinal = Regex("(?<![\\p{L}\\p{N}])([1-9][0-9]?)[.]\\h+($ORDINAL_NOUN)(?!\\p{L})")
// A pair or chain of capital initials followed by a proper name is less ambiguous than
// a single initial, which could be the end of a sentence or a list label.
private val spacedInitials = Regex("(?<![\\p{L}\\p{N}])(?:\\p{Lu}[.]\\h+){2,8}(?=\\p{Lu}\\p{Ll})")

/** Periods that belong to words, dates or multi-initial names rather than sentence punctuation. */
internal fun nonTerminalDots(text: String, language: VoiceLanguage): Set<Int> = buildSet {
    addAll(abbreviationDots(text, language))
    addDots(spacedInitials, text)
    if (language == VoiceLanguage.GERMAN) {
        addDots(germanCalendar, text)
        addDots(germanNumericDate, text)
        addDots(germanOrdinal, text)
    }
}

/** Also retain the word immediately before a German date/ordinal so its inflection survives chunking. */
internal fun protectedChunkEnds(text: String, language: VoiceLanguage): Set<Int> = buildSet {
    addAll(nonTerminalDots(text, language))
    if (language == VoiceLanguage.GERMAN) {
        for (pattern in listOf(germanCalendar, germanNumericDate, germanOrdinal)) {
            pattern.findAll(text).forEach { match ->
                var previous = match.range.first - 1
                while (previous >= 0 && text[previous].isWhitespace()) previous--
                if (previous >= 0 && text[previous].isLetter()) add(previous)
            }
        }
    }
}

/** Collect original UTF-16 indices, leaving the original article and its offsets untouched. */
private fun MutableSet<Int>.addDots(pattern: Regex, text: String) {
    pattern.findAll(text).forEach { match ->
        match.value.forEachIndexed { index, char ->
            if (char == '.') add(match.range.first + index)
        }
    }
}
