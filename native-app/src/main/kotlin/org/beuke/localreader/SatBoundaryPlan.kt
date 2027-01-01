@file:Suppress("TooManyFunctions") // One cohesive, pure module for bounded text and UTF-16 boundary planning.

package org.beuke.localreader

import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ln

/** Optional reader-only segmentation. Missing or unknown values preserve the old plan. */
enum class ReaderSegmentation { ICU, SAT;
    companion object {
        fun decode(name: String?) = entries.firstOrNull { it.name == name } ?: ICU
    }
}

/** A stable group of old segments carrying their original summed progress weight. */
internal data class WeightedBlock(val segment: Segment, val characters: Int)

/** Coalesce old sentence chunks without changing the saved document-progress denominator. */
internal fun readerBlocks(segments: List<Segment>): List<WeightedBlock> = buildList {
    var current = ""
    var words = 0
    var characters = 0
    var first = false
    fun flush() {
        if (current.isNotEmpty()) add(WeightedBlock(Segment(current, first), characters))
        current = ""
        words = 0
        characters = 0
    }
    for (segment in segments) {
        val count = segment.text.count { it == ' ' } + 1
        val overLimit = words + count > BLOCK_WORDS ||
            current.length + segment.text.length + 1 > ReadingPlan.MAX_SEGMENT_LENGTH
        if (current.isNotEmpty() && (segment.paragraph || overLimit)) flush()
        if (current.isEmpty()) first = segment.paragraph
        current = if (current.isEmpty()) segment.text else "$current ${segment.text}"
        words += count
        characters += segment.text.length
    }
    flush()
}

private const val BLOCK_WORDS = 50
private const val SAT_BLOCK_TOKENS = 510
private const val SAT_STRIDE_TOKENS = 256
private const val MAX_CONTEXT_CHARS = ReadingPlan.MAX_SEGMENT_LENGTH * 3 + 2
private const val MAX_VOCABULARY = 250002
private val punctuation = Regex("""[.!?…।॥]+(?:[ ]?["“”«»‘’'›‹)\]}])*""")

/** One block and at most its immediate same-paragraph neighbors; no whole-book neural pass. */
internal data class SatBlock(val text: String, val before: String, val after: String, val paragraphNext: Boolean) {
    val start = if (before.isEmpty()) 0 else before.length + 1
    val end = start + text.length
    val context = listOf(before, text, after).filter(String::isNotEmpty).joinToString(" ")

    init {
        require(text.isNotEmpty() && text.length <= ReadingPlan.MAX_SEGMENT_LENGTH)
        require(context.length <= MAX_CONTEXT_CHARS)
    }
}

/** A bounded synthesis call and its semantic silence, separate from persisted progress. */
internal data class ReaderSpeechPart(val text: String, val pause: SpeechPause)

/** Preserve actual paragraph boundaries when selecting a block and its neighboring context. */
internal fun ReadingPlan.satBlock(index: Int): SatBlock {
    val current = segments[index]
    val next = segments.getOrNull(index + 1)
    val previous = if (current.paragraph) "" else segments.getOrNull(index - 1)?.text.orEmpty()
    return SatBlock(current.text, previous, next?.takeUnless { it.paragraph }?.text.orEmpty(), next?.paragraph == true)
}

/** Original UTF-16 candidate ends; never insert, remove or reinterpret source characters. */
internal fun satCandidateRanges(text: String): Sequence<IntRange> = punctuation.findAll(text).map { it.range }

internal fun satCandidates(text: String): Set<Int> = satCandidateRanges(text).map { it.last + 1 }.toSet()

/** ICU fallback uses the same context and project punctuation veto, without changing block indices. */
private fun fallbackBoundaries(text: String, language: VoiceLanguage): Set<Int> = buildSet {
    val cursor = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language.tag))
    val punctuationRuns = satCandidateRanges(text).toList()
    var start = 0
    forEachSentence(text, cursor, language) { sentence ->
        // forEachSentence emits the unmodified substring, including trailing whitespace.
        val rawEnd = start + sentence.trimEnd().length
        // JVM/Android rules may split before a German closing quote. Keep its punctuation run intact.
        val aligned = punctuationRuns.firstOrNull { rawEnd > it.first && rawEnd <= it.last + 1 }
        add(aligned?.let { it.last + 1 } ?: rawEnd)
        start += sentence.length
    }
}

/** Choose only actual punctuation candidates from the model. Fall back to ICU inside this block. */
internal fun renderSatBlock(
    block: SatBlock,
    boundaries: Set<Int>?,
    language: VoiceLanguage,
): List<ReaderSpeechPart> {
    val ends = boundaries?.intersect(satCandidates(block.context)) ?: fallbackBoundaries(block.context, language)
    val inner = ends.filter { it > block.start && it < block.end }.sorted()
    var start = block.start
    val result = mutableListOf<ReaderSpeechPart>()
    for (end in inner + block.end) {
        val text = block.context.substring(start, end).trim()
        if (text.isNotEmpty()) result.add(ReaderSpeechPart(text, partPause(block, ends, text, end)))
        start = end
    }
    check(result.isNotEmpty())
    return result
}

/** Block boundaries are only storage boundaries; an unconfirmed period must not create full-stop silence. */
private fun partPause(block: SatBlock, ends: Set<Int>, text: String, end: Int): SpeechPause = when {
    end == block.end && block.paragraphNext -> SpeechPause.PARAGRAPH
    end in ends || (end == block.end && block.after.isEmpty()) -> SpeechPause.after(text)
    SpeechPause.after(text) == SpeechPause.SENTENCE -> SpeechPause.CONTINUATION
    else -> SpeechPause.after(text)
}

/** An XLM-R token ID and exclusive end mapped from native UTF-8 bytes to Kotlin UTF-16 units. */
internal data class SatToken(val id: Long, val end: Int)

/** Translate byte ends exactly, including supplementary-plane characters. Reject malformed UTF-16. */
internal fun satTokens(text: String, native: IntArray): List<SatToken> {
    require(native.size % 2 == 0)
    val ends = utf8Ends(text)
    return native.asList().chunked(2).map { (id, offset) ->
        require(id in 0 until MAX_VOCABULARY && offset in ends.indices && ends[offset] >= 0)
        SatToken(id.toLong(), ends[offset])
    }
}

@Suppress("MagicNumber") // UTF-8 code-point byte-width bounds.
private fun utf8Ends(text: String): IntArray {
    val ends = IntArray(text.toByteArray(Charsets.UTF_8).size + 1) { -1 }
    ends[0] = 0
    var index = 0
    var offset = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        require(cp !in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code) { "Malformed Unicode text" }
        val length = when {
            cp <= 0x7f -> 1
            cp <= 0x7ff -> 2
            cp <= 0xffff -> 3
            else -> 4
        }
        index += Character.charCount(cp)
        offset += length
        ends[offset] = index
    }
    return ends
}

/** Upstream SaT uses at most 510 content tokens plus BOS/EOS and a 256-token stride. */
internal fun satWindows(count: Int): List<IntRange> = buildList {
    require(count >= 0)
    var start = 0
    while (start < count) {
        val end = minOf(start + SAT_BLOCK_TOKENS, count)
        val actual = maxOf(0, end - SAT_BLOCK_TOKENS)
        add(actual until end)
        if (end == count) break
        start += SAT_STRIDE_TOKENS
    }
}

/** Project averaged model logits onto original punctuation only, excluding standalone metaspace. */
internal fun satBoundaryScores(text: String, tokens: List<SatToken>, sums: FloatArray, counts: IntArray): Set<Int> {
    val threshold = ln(SAT_THRESHOLD / (1 - SAT_THRESHOLD)).toFloat()
    val scores = mutableMapOf<Int, Float>()
    tokens.forEachIndexed { index, token ->
        check(counts[index] > 0 && sums[index].isFinite())
        if (token.id != METASPACE_ID) scores[token.end] = sums[index] / counts[index]
    }
    return satCandidateRanges(text).filter { candidate ->
        (candidate.first + 1..candidate.last + 1).any { (scores[it] ?: Float.NEGATIVE_INFINITY) > threshold }
    }.map { it.last + 1 }.toSet()
}

private const val SAT_THRESHOLD = 0.25
private const val METASPACE_ID = 6L
