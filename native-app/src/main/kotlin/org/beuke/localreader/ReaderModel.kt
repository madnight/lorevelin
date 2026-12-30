package org.beuke.localreader

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToLong

enum class VoiceLanguage(val tag: String, val title: String, val voices: List<String>, val wpm: Int = 150) {
    ENGLISH("en", "English", listOf("Eleanor","Martha","Serena","Iris","Grace","Edith","Otis","Vincent","Max","Danny")),
    GERMAN("de","German",listOf("Anna","Mia","Lukas","Paul"),135),
    SPANISH("es","Spanish",listOf("Sofia","Elena","Pablo","Mateo")),
    ITALIAN("it","Italian",listOf("Francesca","Alessandro","Giorgio","Davide")),
    PORTUGUESE("pt","Portuguese (Brazil)",listOf("Juliana","Larissa","Gustavo","Caio")),
    RUSSIAN("ru","Russian",listOf("Olga","Tatiana","Sergei","Alexei")),
    HINDI("hi","Hindi",listOf("Priya","Ananya","Arjun","Vikram")),
    FRENCH("fr","French",listOf("Juliette","Gabriel","Nicolas"));
    fun voice(name: String): String {
        require(voices.any { it.equals(name, ignoreCase = true) })
        return "nano:$tag:${name.lowercase(Locale.ROOT)}"
    }
    companion object {
        fun fromTag(tag: String?) = entries.firstOrNull {
            it.tag == tag.orEmpty().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        } ?: ENGLISH
        fun detect(text: String): VoiceLanguage {
            val sample = text.take(8000).lowercase(Locale.ROOT)
            if (sample.count { it in '\u0400'..'\u04ff' } > 4) return RUSSIAN
            if (sample.count { it in '\u0900'..'\u097f' } > 4) return HINDI
            val signals = mapOf(
                ENGLISH to "the and is are of to that with this from were for not have will by as in",
                GERMAN to "der die das den dem des ein eine einer und ist sind nicht mit für auf von im zu auch sich werden dass",
                SPANISH to "el la los las un una y de del es son que con para por en como no se",
                ITALIAN to "il lo gli le un una e di del della sono che con per nel come non si",
                PORTUGUESE to "o a os as um uma e do da dos das são que com para por em não se",
                FRENCH to "le la les un une et de du des est sont que avec pour dans pas sur ce"
            )
            val words = Regex("\\p{L}+").findAll(sample).map { it.value }.toList()
            val scored = signals.map { (lang, wordsList) ->
                val accepted = wordsList.split(' ').toSet()
                lang to words.count { it in accepted }
            }.sortedByDescending { it.second }
            return scored.first().takeIf { it.second >= 2 && it.second > scored[1].second }?.first ?: ENGLISH
        }
    }
}

data class Voice(val language: VoiceLanguage, val name: String) {
    init { require(language.voices.any { it.equals(name, ignoreCase = true) }) }
    val id get() = language.voice(name)
    companion object {
        fun resolve(id: String?, language: VoiceLanguage): Voice {
            val parts = id.orEmpty().split(':')
            if (parts.size == 3 && parts[0] == "nano") {
                val lang = VoiceLanguage.entries.firstOrNull { it.tag == parts[1] }
                val known = lang?.voices?.firstOrNull { it.equals(parts[2], ignoreCase = true) }
                if (lang != null && known != null) return Voice(lang, known)
            }
            return Voice(language, language.voices.first())
        }
    }
}

data class Position(val index: Int, val fraction: Double) {
    fun normalized(count: Int): Position {
        val safeIndex = index.coerceIn(0, count)
        val f = fraction.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0
        return Position(safeIndex, if (safeIndex == count) 0.0 else f)
    }
}

data class Segment(val text: String, val paragraph: Boolean)

class ReadingPlan private constructor(val segments: List<Segment>) {
    private val offsets = LongArray(segments.size + 1)
    init { segments.forEachIndexed { index, segment -> offsets[index + 1] = offsets[index] + segment.text.length } }
    val totalCharacters get() = offsets.last()
    fun progress(position: Position): Double {
        if (totalCharacters == 0L) return 0.0
        val p = position.normalized(segments.size)
        if (p.index == segments.size) return 1.0
        return (offsets[p.index] + segments[p.index].text.length * p.fraction) / totalCharacters
    }
    fun seek(percent: Double): Position {
        if (segments.isEmpty()) return Position(0,0.0)
        val p = percent.takeIf(Double::isFinite)?.coerceIn(0.0,1.0) ?: 0.0
        if (p == 1.0) return Position(segments.size,0.0)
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
        private val words = Regex("\\S+")
        fun create(text: String, language: VoiceLanguage): ReadingPlan {
            require(text.length <= MAX_TEXT) { "Document exceeds the text limit" }
            val result = mutableListOf<Segment>()
            val iterator = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language.tag))
            for (p in text.lineSequence().map(String::trim).filter(String::isNotEmpty)) {
                var paragraph = true
                fun emit(value: String) {
                    if (value.isNotEmpty()) { result.add(Segment(value, paragraph)); paragraph = false }
                }
                iterator.setText(p)
                var start = iterator.first()
                var end = iterator.next()
                while (end != BreakIterator.DONE) {
                    val chunk = StringBuilder()
                    var count = 0
                    fun flush() { emit(chunk.toString()); chunk.setLength(0); count = 0 }
                    for (word in words.findAll(p.substring(start,end)).map { it.value }) {
                        if (word.length > 500) {
                            flush()
                            var i = 0
                            while (i < word.length) {
                                var last = (i + 500).coerceAtMost(word.length)
                                if (last < word.length && word[last].isLowSurrogate()) last--
                                emit(word.substring(i,last)); i = last
                            }
                        } else {
                            if (count >= 50 || chunk.length + word.length + (if (count > 0) 1 else 0) > 500) flush()
                            if (count > 0) chunk.append(' ')
                            chunk.append(word); count++
                        }
                    }
                    flush()
                    start = end; end = iterator.next()
                }
            }
            return ReadingPlan(result.toList())
        }
    }
}

private val wordPattern = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:[’'‐‑-][\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*)*+")
fun estimatedSeconds(text: String, language: VoiceLanguage): Long {
    val count=wordPattern.findAll(text).count()
    return if(count==0)0 else (count*60.0/language.wpm).roundToLong().coerceAtLeast(1)
}
fun clock(seconds: Long): String {
    val t = seconds.coerceAtLeast(0)
    val h = t / 3600
    val m = (t / 60) % 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT,h,m,s) else "%d:%02d".format(Locale.ROOT,m,s)
}
