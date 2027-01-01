package org.beuke.localreader

import ai.onnxruntime.OrtEnvironment
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real native tokenizer and packed ONNX regression against frozen desktop predictions. */
@RunWith(AndroidJUnit4::class)
class SatBoundaryAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val scheduler = SynthesisScheduler()

    /** Measures real emulator first pass, corpus parity, gold accuracy and sampled PSS. */
    @Test
    fun nativeCorpusParity(): Unit = runBlocking {
        withContext(Dispatchers.Default) {
            context.graph.synthesis.releaseIdleModel()
            val baseline = Debug.getPss()
            val started = SystemClock.elapsedRealtime()
            SatBoundaryEngine(context, OrtEnvironment.getEnvironment()).use { engine ->
                val fixture = instrumentation.context.assets.open("sat/corpus.json")
                    .bufferedReader().use { JSONArray(it.readText()) }
                var matched = 0
                var truePositive = 0
                var falsePositive = 0
                var falseNegative = 0
                var firstMs = 0L
                var warmNanos = 0L
                var sampleNanos = 0L
                var peak = baseline
                for (index in 0 until fixture.length()) {
                    val row = fixture.getJSONObject(index)
                    val text = row.getString("text")
                    val inferenceStarted = SystemClock.elapsedRealtimeNanos()
                    val found = requireNotNull(engine.boundaries(text, scheduler)) {
                        "Native model unexpectedly fell back for " + row.getString("id")
                    }.filter { it < text.length }.toSet()
                    if (index == 0) firstMs = SystemClock.elapsedRealtime() - started
                    else warmNanos += SystemClock.elapsedRealtimeNanos() - inferenceStarted
                    if (found == row.offsets("expected")) matched++
                    val gold = row.offsets("gold")
                    truePositive += found.intersect(gold).size
                    falsePositive += (found - gold).size
                    falseNegative += (gold - found).size
                    val sampleStarted = SystemClock.elapsedRealtimeNanos()
                    peak = maxOf(peak, Debug.getPss())
                    sampleNanos += SystemClock.elapsedRealtimeNanos() - sampleStarted
                }
                val f1 = 2.0 * truePositive / (2 * truePositive + falsePositive + falseNegative)
                Log.i("LorevelinBenchmark", "SAT_RESULT " + JSONObject()
                    .put("first_ms", firstMs)
                    .put("corpus_ms", SystemClock.elapsedRealtime() - started)
                    .put("warm_mean_ms", warmNanos / 1_000_000.0 / (fixture.length() - 1))
                    .put("pss_mean_ms", sampleNanos / 1_000_000.0 / fixture.length())
                    .put("rows", fixture.length()).put("exact_host_matches", matched)
                    .put("tp", truePositive).put("fp", falsePositive).put("fn", falseNegative)
                    .put("f1", f1).put("baseline_pss_kib", baseline).put("peak_pss_kib", peak))
                assertTrue("Host/native parity: $matched of ${fixture.length()}", matched >= 267)
                assertTrue("Neural accuracy: $f1", f1 >= 0.97)
                assertTrue("Sampled memory exceeded 2 GiB: $peak KiB", peak < 2 * 1024 * 1024)
                validateHoldout(engine)
            }
        }
    }

    /** Independently authored examples preserve the known model limitation rather than tune on it. */
    private suspend fun validateHoldout(engine: SatBoundaryEngine) {
        val rows = instrumentation.context.assets.open("sat/holdout.json")
            .bufferedReader().use { JSONArray(it.readText()) }
        var exact = 0
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val text = row.getString("text")
            val found = requireNotNull(engine.boundaries(text, scheduler)).filter { it < text.length }.toSet()
            assertEquals(row.getString("id"), row.offsets("expected"), found)
            if (found == row.offsets("gold")) exact++
        }
        assertTrue("Independent holdout: $exact", exact >= 9)
        assertEquals(null, engine.boundaries("Literal <s>. Another sentence.", scheduler))
        assertTrue(requireNotNull(engine.boundaries("One sentence. Another.", scheduler)).isNotEmpty())
    }

    /** Exercise real synthesis and bounded seek on a book-sized plan without whole-book inference. */
    @Test
    fun optionalNarrationAndBookSeek(): Unit = runBlocking {
        withContext(Dispatchers.Default) {
            val text = "Am 6. Dezember kommt der Nikolaus. Danach wird gefeiert.\n".repeat(12_000)
            val plan = ReadingPlan.create(text, VoiceLanguage.GERMAN, ReaderSegmentation.SAT)
            val legacy = ReadingPlan.create(text, VoiceLanguage.GERMAN)
            assertEquals(legacy.totalCharacters, plan.totalCharacters)
            val saved = 0.37
            val reopened = ReadingPlan.create(text, VoiceLanguage.GERMAN, ReaderSegmentation.SAT)
            assertEquals(plan.seek(saved), reopened.seek(saved))
            val engine = context.graph.synthesis
            val voice = Voice(VoiceLanguage.GERMAN, VoiceLanguage.GERMAN.voices.first())
            val file = File.createTempFile("sat-test", ".wav", context.cacheDir)
            try {
                val started = SystemClock.elapsedRealtime()
                WavWriter(file).use { writer ->
                    assertTrue(renderReaderAudio(engine, plan, 0, voice, writer, PausePacing.NORMAL))
                    assertTrue(writer.durationMs > 0L)
                }
                val part = engine.readerSpeech(plan.satBlock(plan.seek(saved).index), VoiceLanguage.GERMAN)
                assertTrue(part.cacheable)
                assertTrue(part.parts.any { it.text.contains("6. Dezember") })
                assertTrue(Debug.getPss() < 2 * 1024 * 1024)
                Log.i("LorevelinBenchmark", "SAT_BOOK_RESULT " + JSONObject()
                    .put("characters", text.length).put("blocks", plan.segments.size)
                    .put("first_block_ms", SystemClock.elapsedRealtime() - started)
                    .put("pss_kib", Debug.getPss()))
            } finally {
                file.delete()
                engine.releaseIdleModel()
            }
        }
    }

    /** Preference is durable, defaults to ICU for unknown values, and does not change system TTS. */
    @Test
    fun segmentationPreferenceRoundTrip() {
        val graph = context.graph
        val previous = graph.readerSegmentation.value
        try {
            graph.setReaderSegmentation(ReaderSegmentation.SAT)
            assertEquals(ReaderSegmentation.SAT, SegmentationPreferences.get(context))
            assertEquals(ReaderSegmentation.SAT, graph.readerSegmentation.value)
            assertEquals(ReaderSegmentation.ICU, ReadingPlan.create("One. Two.", VoiceLanguage.ENGLISH).mode)
            graph.setReaderSegmentation(ReaderSegmentation.ICU)
            assertEquals(ReaderSegmentation.ICU, SegmentationPreferences.get(context))
        } finally {
            graph.setReaderSegmentation(previous)
        }
    }

    private fun JSONObject.offsets(key: String): Set<Int> = getJSONArray(key).let { values ->
        (0 until values.length()).map(values::getInt).toSet()
    }
}
