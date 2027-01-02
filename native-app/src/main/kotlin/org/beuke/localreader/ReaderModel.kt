package org.beuke.localreader

import java.io.Closeable
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToLong

private const val GERMAN_WORDS_PER_MINUTE = 135
private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60

/**
 * Bundled model language, selectable speakers and nominal reading rate (not a measured duration).
 */
enum class VoiceLanguage(
    val tag: String,
    val title: String,
    val voices: List<String>,
    val wpm: Int = 150,
) {
    ENGLISH(
        "en",
        "English",
        listOf(
            "Eleanor",
            "Martha",
            "Serena",
            "Iris",
            "Grace",
            "Edith",
            "Otis",
            "Vincent",
            "Max",
            "Danny",
        ),
    ),
    GERMAN("de", "German", listOf("Anna", "Mia", "Lukas", "Paul"), GERMAN_WORDS_PER_MINUTE),
    SPANISH("es", "Spanish", listOf("Sofia", "Elena", "Pablo", "Mateo")),
    ITALIAN("it", "Italian", listOf("Francesca", "Alessandro", "Giorgio", "Davide")),
    PORTUGUESE("pt", "Portuguese (Brazil)", listOf("Juliana", "Larissa", "Gustavo", "Caio")),
    RUSSIAN("ru", "Russian", listOf("Olga", "Tatiana", "Sergei", "Alexei")),
    HINDI("hi", "Hindi", listOf("Priya", "Ananya", "Arjun", "Vikram")),
    FRENCH("fr", "French", listOf("Juliette", "Gabriel", "Nicolas"));

    /** Returns the persisted voice ID; rejects names absent from this language pack. */
    fun voice(name: String): String {
        require(voices.any { it.equals(name, ignoreCase = true) })
        return "nano:$tag:${name.lowercase(Locale.ROOT)}"
    }

    companion object {
        private const val SAMPLE_CHARS = 8000
        private const val MIN_SCRIPT_CHARS = 5

        /**
         * Resolves a primary language subtag, defaulting missing or unsupported tags to English.
         */
        fun fromTag(tag: String?) =
            entries.firstOrNull {
                it.tag ==
                    tag.orEmpty().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
            } ?: ENGLISH

        /**
         * Heuristic over the first 8,000 UTF-16 units. Ambiguous Latin-script samples default to
         * English.
         */
        fun detect(text: String): VoiceLanguage {
            val sample = text.take(SAMPLE_CHARS).lowercase(Locale.ROOT)
            return when {
                sample.count { it in '\u0400'..'\u04ff' } >= MIN_SCRIPT_CHARS -> RUSSIAN
                sample.count { it in '\u0900'..'\u097f' } >= MIN_SCRIPT_CHARS -> HINDI
                else -> detectLatin(sample)
            }
        }

        private val signals =
            mapOf(
                ENGLISH to "the and is are of to that with this from were for not have will by as in",
                GERMAN to "der die das den dem des ein eine einer und ist sind nicht mit für auf von im zu " +
                    "auch sich werden dass",
                SPANISH to "el la los las un una y de del es son que con para por en como no se",
                ITALIAN to "il lo gli le un una e di del della sono che con per nel come non si",
                PORTUGUESE to "o a os as um uma e do da dos das são que com para por em não se",
                FRENCH to "le la les un une et de du des est sont que avec pour dans pas sur ce",
            ).mapValues { (_, words) -> words.split(' ').toSet() }

        private fun detectLatin(sample: String): VoiceLanguage {
            val words = Regex("\\p{L}+").findAll(sample).map { it.value }.toList()
            val scored =
                signals
                    .map { (lang, accepted) -> lang to words.count { it in accepted } }
                    .sortedByDescending { it.second }
            return scored.first().takeIf { it.second >= 2 && it.second > scored[1].second }?.first
                ?: ENGLISH
        }
    }
}

/** Keep the detected and currently selected languages available even when not preferred. */
internal fun readerVoiceLanguages(
    detected: VoiceLanguage,
    current: VoiceLanguage,
    preferred: Set<VoiceLanguage>,
    showAll: Boolean,
): List<VoiceLanguage> = (listOf(detected, current) + VoiceLanguage.entries.filter {
    showAll || it in preferred
}).distinct()

/** A speaker known to the selected model; lookup is case insensitive. */
data class Voice(val language: VoiceLanguage, val name: String, val model: SpeechModel = SpeechModel.NANO) {
    init {
        require(model.voices(language).any { it.equals(name, ignoreCase = true) })
    }

    val id
        get() = "${model.tag}:${language.tag}:${name.lowercase(Locale.ROOT)}"

    companion object {
        private const val VOICE_ID_PARTS = 3

        /** Resolve an exact installed voice ID, rejecting unknown model/language/name combinations. */
        fun parse(id: String?): Voice? {
            val parts = id.orEmpty().split(':')
            if (parts.size != VOICE_ID_PARTS) return null
            val model = SpeechModel.entries.firstOrNull { it.tag == parts[0] }
            val language = VoiceLanguage.entries.firstOrNull { it.tag == parts[1] }
            val name = if (model != null && language != null)
                model.voices(language).firstOrNull { it.equals(parts[2], ignoreCase = true) }
            else null
            return if (model != null && language != null && name != null) Voice(language, name, model) else null
        }

        /** Preserve the chosen language and shared speakers when changing between model families. */
        fun resolve(id: String?, language: VoiceLanguage, model: SpeechModel = SpeechModel.NANO): Voice {
            val original = parse(id)
            val selectedLanguage = original?.language ?: language
            val available = model.voices(selectedLanguage)
            val name = available.firstOrNull { it.equals(original?.name, ignoreCase = true) } ?: available.first()
            return Voice(selectedLanguage, name, model)
        }
    }
}

/** Segment index and fractional offset within that segment, not within the document. */
data class Position(val index: Int, val fraction: Double) {
    /** Clamp to a plan of [count] segments. Its end sentinel is `(count, 0.0)`. */
    fun normalized(count: Int): Position {
        val safeIndex = index.coerceIn(0, count)
        val f = fraction.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0
        return Position(safeIndex, if (safeIndex == count) 0.0 else f)
    }
}

/** A synthesis input. [paragraph] marks the first segment of a nonblank input line. */
data class Segment(val text: String, val paragraph: Boolean)

/** Segments and cumulative UTF-16 lengths shared by rendering, playback and export. */
class ReadingPlan private constructor(
    val segments: List<Segment>,
    private val offsets: LongArray,
    internal val chapters: List<PlanChapter> = emptyList(),
    val mode: ReaderSegmentation = ReaderSegmentation.ICU,
    internal val language: VoiceLanguage = VoiceLanguage.ENGLISH,
) : Closeable {
    /** Release the optional temporary disk-backed text index. */
    override fun close() { (segments as? Closeable)?.close() }


    val totalCharacters
        get() = offsets.last()

    /** The canonical ICU weight, not the coalesced block text length. */
    internal fun characters(index: Int): Int = (offsets[index + 1] - offsets[index]).toInt()

    /**
     * Converts a segment position to persisted document progress in constant time; empty plans
     * yield zero.
     */
    fun progress(position: Position): Double {
        val p = position.normalized(segments.size)
        return when {
            totalCharacters == 0L -> 0.0
            p.index == segments.size -> 1.0
            else -> (offsets[p.index] + (offsets[p.index + 1] - offsets[p.index]) * p.fraction) / totalCharacters
        }
    }

    /** Preserve paragraph spacing without placing a long pause inside a sentence fragment. */
    internal fun pauseAfter(index: Int): SpeechPause =
        if (segments.getOrNull(index + 1)?.paragraph == true) SpeechPause.PARAGRAPH
        else SpeechPause.after(segments[index].text)

    /** Finds a segment in logarithmic time. [percent] is in 0..1, not 0..100. */
    fun seek(percent: Double): Position {
        val p = percent.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0
        return if (segments.isEmpty() || p == 1.0) Position(segments.size, 0.0) else findPosition(p)
    }

    private fun findPosition(p: Double): Position {
        // Compare in progress space: multiplying a saved boundary back can round down.
        var lo = 0
        var hi = segments.size
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            val boundary = offsets[mid].toDouble() / totalCharacters
            if (p == boundary) return Position(mid, 0.0)
            if (boundary < p) lo = mid else hi = mid
        }
        val target = p * totalCharacters
        return Position(lo, (target - offsets[lo]) / (offsets[lo + 1] - offsets[lo]))
    }

    companion object {
        const val MAX_TEXT = 2_000_000
        internal const val MAX_SEGMENT_LENGTH = 500

        /**
         * Builds a plan without I/O. Call off the UI thread for long documents.
         *
         * @throws IllegalArgumentException if [text] exceeds [MAX_TEXT].
         */
        fun create(
            text: String, language: VoiceLanguage, mode: ReaderSegmentation = ReaderSegmentation.ICU,
        ): ReadingPlan {
            require(text.length <= MAX_TEXT) { "Document exceeds the text limit" }
            val result = mutableListOf<Segment>()
            val iterator = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language.tag))
            for (line in text.lineSequence().map(String::trim).filter(String::isNotEmpty)) {
                val paragraphStart = result.size
                forEachSentence(line, iterator, language) { sentence ->
                    emitChunks(sentence, language) { chunk ->
                        result.add(Segment(chunk, result.size == paragraphStart))
                    }
                }
            }
            if (mode == ReaderSegmentation.SAT) return neuralPlan(result, language)
            val offsets = LongArray(result.size + 1)
            result.forEachIndexed { index, segment -> offsets[index + 1] = offsets[index] + segment.text.length }
            return ReadingPlan(result.toList(), offsets, language = language)
        }

        /** Keep exact canonical progress weights while grouping old chunks for bounded neural analysis. */
        private fun neuralPlan(segments: List<Segment>, language: VoiceLanguage): ReadingPlan {
            val blocks = readerBlocks(segments)
            val offsets = LongArray(blocks.size + 1)
            blocks.forEachIndexed { index, block -> offsets[index + 1] = offsets[index] + block.characters }
            return ReadingPlan(blocks.map { it.segment }, offsets, mode = ReaderSegmentation.SAT, language = language)
        }

        /** Create a plan with precomputed offsets, avoiding eager loading of disk-backed text. */
        internal fun disk(
            segments: DiskSegments,
            records: List<SegmentRecord>,
            chapters: List<PlanChapter>,
            mode: ReaderSegmentation = ReaderSegmentation.ICU,
            language: VoiceLanguage = VoiceLanguage.ENGLISH,
        ): ReadingPlan {
            val offsets = LongArray(records.size + 1)
            records.forEachIndexed { index, record -> offsets[index + 1] = offsets[index] + record.chars }
            return ReadingPlan(segments, offsets, chapters.toList(), mode, language)
        }
    }
}

private val wordPattern =
    Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:[’'‐‑-][\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*)*+")

/** Estimates listening time from word count, independent of the actual synthesized audio. */
fun estimatedSeconds(text: String, language: VoiceLanguage): Long =
    estimatedSeconds(wordPattern.findAll(text).count(), language)

internal fun estimatedSeconds(words: Int, language: VoiceLanguage): Long =
    if (words == 0) 0 else (words.toDouble() * SECONDS_PER_MINUTE / language.wpm).roundToLong().coerceAtLeast(1)

/** Stable display of elapsed time; negative durations display as zero. */
fun clock(seconds: Long): String {
    val t = seconds.coerceAtLeast(0)
    val minutes = t / SECONDS_PER_MINUTE
    val h = minutes / MINUTES_PER_HOUR
    val m = minutes % MINUTES_PER_HOUR
    val s = t % SECONDS_PER_MINUTE
    return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s)
    else "%d:%02d".format(Locale.ROOT, m, s)
}
