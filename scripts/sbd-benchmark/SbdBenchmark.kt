package org.beuke.localreader

import com.ibm.icu.text.BreakIterator as IcuBreakIterator
import com.ibm.icu.util.VersionInfo
import opennlp.tools.sentdetect.SentenceDetectorME
import opennlp.tools.sentdetect.SentenceModel
import java.io.File
import java.text.CharacterIterator
import java.text.BreakIterator
import java.util.Base64
import java.util.Locale
import kotlin.system.measureNanoTime

/** Run the production postprocessor against ICU4J 75.1, the public Android 15 ICU version. */
private class IcuAdapter(private val delegate: IcuBreakIterator) : BreakIterator() {
    override fun first() = delegate.first()
    override fun last() = delegate.last()
    override fun next(n: Int) = delegate.next(n)
    override fun next() = delegate.next()
    override fun previous() = delegate.previous()
    override fun following(offset: Int) = delegate.following(offset)
    override fun current() = delegate.current()
    override fun getText(): CharacterIterator = delegate.text
    override fun setText(newText: CharacterIterator) = delegate.setText(newText)
}

private data class Sample(val id: String, val language: String, val text: String)

private fun loadDetector(language: String): SentenceDetectorME {
    val treebank = if (language == "de") "gsd" else "ewt"
    val resource = "opennlp-$language-ud-$treebank-sentence-1.3-2.5.4.bin"
    val input = requireNotNull(SentenceDetectorME::class.java.classLoader.getResourceAsStream(resource))
    return input.use { SentenceDetectorME(SentenceModel(it)) }
}

/** Ignore trailing whitespace and document-end boundaries, retaining UTF-16 offsets. */
private fun interior(text: String, end: Int): Int? {
    var position = end
    while (position > 0 && text[position - 1].isWhitespace()) position--
    return position.takeIf { it > 0 && it < text.trimEnd().length }
}

private fun icuBoundaries(iterator: BreakIterator, text: String): List<Int> = buildList {
    iterator.setText(text)
    iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        interior(text, end)?.let(::add)
        end = iterator.next()
    }
}

private fun lorevelinBoundaries(iterator: BreakIterator, sample: Sample): List<Int> = buildList {
    val language = VoiceLanguage.entries.first { it.tag == sample.language }
    var end = 0
    // Identical production boundary filter; input is a single cleaned paragraph.
    forEachSentence(sample.text, iterator, language) { sentence ->
        end += sentence.length
        interior(sample.text, end)?.let(::add)
    }
    check(end == sample.text.length)
}

private fun openNlpBoundaries(detector: SentenceDetectorME, sample: Sample): List<Int> =
    detector.sentPosDetect(sample.text).mapNotNull { interior(sample.text, it.end) }

/** Give the alternative detector the same existing ordinal/abbreviation veto for a fair comparison. */
private fun openNlpWithRules(detector: SentenceDetectorME, sample: Sample): List<Int> {
    val language = VoiceLanguage.entries.first { it.tag == sample.language }
    val protected = nonTerminalDots(sample.text, language)
    return openNlpBoundaries(detector, sample).filter { it - 1 !in protected }
}

/** The isolated benchmark deliberately does not modify the reader or bundle test dependencies. */
fun main(args: Array<String>) {
    val samples = File(args[0]).readLines().map { line ->
        val (id, language, encoded) = line.split('\t')
        Sample(id, language, Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8))
    }
    val languages = samples.map { it.language }.distinct()
    val detectors = languages.associateWith(::loadDetector)
    val rawIcu = languages.associateWith { IcuAdapter(IcuBreakIterator.getSentenceInstance(Locale.forLanguageTag(it))) }
    val filteredIcu = languages.associateWith {
        IcuAdapter(IcuBreakIterator.getSentenceInstance(Locale.forLanguageTag("$it-u-ss-standard")))
    }
    val appIcu = languages.associateWith { IcuAdapter(IcuBreakIterator.getSentenceInstance(Locale.forLanguageTag(it))) }
    val methods: Map<String, (Sample) -> List<Int>> = linkedMapOf(
        "icu" to { sample -> icuBoundaries(rawIcu.getValue(sample.language), sample.text) },
        "icu-standard" to { sample -> icuBoundaries(filteredIcu.getValue(sample.language), sample.text) },
        "lorevelin" to { sample -> lorevelinBoundaries(appIcu.getValue(sample.language), sample) },
        "opennlp" to { sample -> openNlpBoundaries(detectors.getValue(sample.language), sample) },
        "opennlp-rules" to { sample -> openNlpWithRules(detectors.getValue(sample.language), sample) },
    )
    File(args[1]).bufferedWriter().use { writer ->
        for ((method, detect) in methods) {
            for (sample in samples) {
                val boundaries = detect(sample)
                check(boundaries == boundaries.distinct().sorted())
                writer.appendLine("${sample.id}\t$method\t${boundaries.joinToString(",")}")
            }
        }
    }
    // Warm up each implementation equally. Benchmarks reuse models and iterate the whole corpus.
    var checksum = 0L
    repeat(8) {
        for (detect in methods.values) for (sample in samples) checksum += detect(sample).size
    }
    println("ICU ${VersionInfo.ICU_VERSION}; Java ${System.getProperty("java.version")}")
    val iterations = 25
    val times = mutableMapOf<String, MutableList<Double>>()
    repeat(3) { round ->
        val rotated = methods.entries.toList().let { it.drop(round) + it.take(round) }
        for ((method, detect) in rotated) {
            val ns = measureNanoTime {
                repeat(iterations) {
                    for (sample in samples) checksum += detect(sample).size
                }
            }
            times.getOrPut(method) { mutableListOf() }.add(ns / 1e6 / iterations)
        }
    }
    File(args[2]).bufferedWriter().use { out ->
        times.forEach { (method, ms) -> out.appendLine("$method\t${ms.joinToString(",")}") }
    }
    println("Validated ${samples.size} inputs; checksum $checksum")
}
