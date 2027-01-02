package org.beuke.localreader

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val BENCHMARK_TAG = "LorevelinBenchmark"
private const val PCM_BYTES_PER_MS = 48.0
private const val NANOS_PER_MS = 1_000_000.0
private const val PSS_INTERVAL_MS = 250L
private const val MIN_PCM_PEAK = 200
private const val MAX_REPETITIONS = 10

/** Opt-in measurements of the same offline engine and segment writer used by playback. */
@RunWith(AndroidJUnit4::class)
class TtsBenchmarkTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** One cold first segment, then a warmed fixed passage; the harness clears data per language. */
    @Test
    fun benchmarkSelectedLanguage(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val tag = args.getString("benchmarkLanguage")
        assumeTrue("Run only via the on-demand benchmark suite", !tag.isNullOrBlank())
        val lang = VoiceLanguage.entries.single { it.tag == tag }
        val repetitions = requireNotNull(args.getString("benchmarkRepetitions")).toInt()
        require(repetitions in 1..MAX_REPETITIONS)
        val plan = ReadingPlan.create(benchmarkPassage(lang), lang)
        val voice = Voice(lang, lang.voices.first())
        val variant = args.getString("benchmarkVariant")
        val stagedMs = stageBenchmarkVariant(variant)
        val engine = context.graph.synthesis
        val baseline = Debug.getPss()
        PssSampler(baseline).use { memory ->
            val cold = segment(engine, voice, plan.segments.first().text)
            val samples = JSONArray()
            repeat(repetitions) {
                val result = passage(engine, voice, plan)
                samples.put(result.json())
            }
            memory.sample()
            val result = JSONObject()
                .put("variant", variant ?: "bundled")
                .put("staging_ms", stagedMs)
                .put("language", lang.tag)
                .put("voice", voice.name)
                .put("segments", plan.segments.size)
                .put("cold_ms", cold.elapsedMs)
                .put("cold_first_pcm_ms", cold.firstPcmMs)
                .put("baseline_pss_kib", baseline)
                .put("peak_pss_kib", memory.peak.get())
                .put("samples", samples)
            Log.i(BENCHMARK_TAG, "RESULT $result")
        }
    }

    /** Stage equivalent private cache paths before timing either variant on an empty app. */
    private fun stageBenchmarkVariant(variant: String?): Long {
        if (variant == null) return 0L
        require(variant == "nano" || variant == "mini")
        val start = SystemClock.elapsedRealtime()
        val assets = if (variant == "mini") InstrumentationRegistry.getInstrumentation().context.assets
            else context.assets
        val prefix = if (variant == "mini") "mini-benchmark" else "nano/model"
        val dir = File(context.cacheDir, "nano-models-v2").apply { mkdirs() }
        for (name in listOf("kitten_tts_2_nano_en_int4.onnx", "voices_en.npz")) {
            assets.open("$prefix/$name").use { input ->
                File(dir, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        return SystemClock.elapsedRealtime() - start
    }

    /**
     * Opt-in measure of observed process PSS immediately after close and actual first-PCM
     * reactivation latency. Allocator retention is reported, not assumed to disappear.
     */
    @Test
    fun benchmarkIdleMemoryAndReactivation(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmarkIdleMemory") == "true")
        val engine = context.graph.synthesis
        engine.releaseIdleModel()
        val voice = Voice(VoiceLanguage.ENGLISH, VoiceLanguage.ENGLISH.voices.first())
        val text = "A quiet library opens its doors before the morning rain."
        val baseline = Debug.getPss()
        val cold = segment(engine, voice, text)
        val warm = segment(engine, voice, text)
        val warmPss = Debug.getPss()
        assertTrue("Model must own a loaded session", engine.releaseIdleModel())
        val releasedPss = Debug.getPss()
        val reactivated = segment(engine, voice, text)
        val reactivatedPss = Debug.getPss()
        Log.i(BENCHMARK_TAG, "IDLE_RESULT " + JSONObject()
            .put("baseline_pss_kib", baseline)
            .put("warm_pss_kib", warmPss)
            .put("released_pss_kib", releasedPss)
            .put("reactivated_pss_kib", reactivatedPss)
            .put("cold", cold.json())
            .put("warm", warm.json())
            .put("reactivated", reactivated.json()))
        engine.releaseIdleModel()
    }

    /** Render each real playback-sized segment to disk, not a single unbounded waveform. */
    private suspend fun passage(engine: NanoEngine, voice: Voice, plan: ReadingPlan): Measurement {
        return plan.segments.fold(Measurement(0.0, 0.0, 0.0)) { result, item ->
            result + segment(engine, voice, item.text)
        }
    }

    /** Time synthesis and WAV finalization; verify non-silent PCM outside the timed interval. */
    private suspend fun segment(engine: NanoEngine, voice: Voice, text: String): Measurement {
        val file = File.createTempFile("benchmark", ".wav", context.cacheDir)
        try {
            val start = SystemClock.elapsedRealtimeNanos()
            var firstPcmMs = 0.0
            WavWriter(file).use { writer ->
                engine.synthesizePcm(text, voice, 1f) { pcm, from, to ->
                    if (firstPcmMs == 0.0 && (from until to).any { kotlin.math.abs(pcm[it]) > MIN_PCM_PEAK / 32768f }) {
                        firstPcmMs = (SystemClock.elapsedRealtimeNanos() - start) / NANOS_PER_MS
                    }
                    writer.append(pcm, from, to)
                }
            }
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - start) / NANOS_PER_MS
            val audioMs = (file.length() - WAV_HEADER_BYTES) / PCM_BYTES_PER_MS
            assertTrue("Actual non-silent WAV expected", audioMs > 0 && containsSpeech(file))
            assertTrue("Non-silent PCM callback was not observed", firstPcmMs > 0)
            return Measurement(audioMs, elapsedMs, firstPcmMs)
        } finally {
            file.delete()
        }
    }
}

/** A bounded streaming scan prevents full waveform retention during validation. */
private fun containsSpeech(file: File): Boolean = DataInputStream(file.inputStream().buffered()).use { input ->
    check(input.skipBytes(WAV_HEADER_BYTES) == WAV_HEADER_BYTES)
    val frames = (file.length() - WAV_HEADER_BYTES) / Short.SIZE_BYTES
    var frame = 0L
    while (frame < frames) {
        val sample = java.lang.Short.reverseBytes(input.readShort()).toInt()
        if (kotlin.math.abs(sample) > MIN_PCM_PEAK) return@use true
        frame++
    }
    false
}

private data class Measurement(val audioMs: Double, val elapsedMs: Double, val firstPcmMs: Double) {
    operator fun plus(other: Measurement) =
        Measurement(audioMs + other.audioMs, elapsedMs + other.elapsedMs,
            if (firstPcmMs > 0) firstPcmMs else other.firstPcmMs)

    fun json() = JSONObject().put("audio_ms", audioMs).put("elapsed_ms", elapsedMs).put("first_pcm_ms", firstPcmMs)
}

/** Sample whole-process proportional set size independently while native inference is executing. */
private class PssSampler(baseline: Long) : Closeable {
    val peak = AtomicLong(baseline)
    private val executor = Executors.newSingleThreadScheduledExecutor()

    init {
        executor.scheduleWithFixedDelay(::sample, 0L, PSS_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    fun sample() {
        peak.accumulateAndGet(Debug.getPss(), ::maxOf)
    }

    override fun close() {
        executor.shutdownNow()
    }
}

/** Fixed original prose in each bundled language; same semantic workload, not equal token counts. */
private fun benchmarkPassage(language: VoiceLanguage): String = when (language) {
    VoiceLanguage.ENGLISH ->
        "The quiet library opens early in the morning. Visitors choose a book and sit near the window. " +
            "Outside, the wind moves through the trees. A small clock marks the passing minutes."
    VoiceLanguage.GERMAN ->
        "Die ruhige Bibliothek öffnet früh am Morgen. Die Besucher wählen ein Buch und sitzen am Fenster. " +
            "Draußen bewegt der Wind die Bäume. Eine kleine Uhr zeigt die vergehenden Minuten an."
    VoiceLanguage.SPANISH ->
        "La biblioteca tranquila abre temprano por la mañana. " +
            "Los visitantes eligen un libro y se sientan junto a la ventana. " +
            "Afuera, el viento mueve los árboles. Un pequeño reloj marca el paso de los minutos."
    VoiceLanguage.ITALIAN ->
        "La biblioteca tranquilla apre presto la mattina. " +
            "I visitatori scelgono un libro e si siedono vicino alla finestra. " +
            "Fuori, il vento muove gli alberi. Un piccolo orologio segna il passare dei minuti."
    VoiceLanguage.PORTUGUESE ->
        "A biblioteca tranquila abre cedo pela manhã. Os visitantes escolhem um livro e se sentam perto da janela. " +
            "Lá fora, o vento move as árvores. Um pequeno relógio marca a passagem dos minutos."
    VoiceLanguage.RUSSIAN ->
        "Тихая библиотека открывается рано утром. Посетители выбирают книгу и садятся у окна. " +
            "На улице ветер качает деревья. Маленькие часы отмечают течение минут."
    VoiceLanguage.HINDI ->
        "शांत पुस्तकालय सुबह जल्दी खुलता है। आगंतुक एक किताब चुनते हैं और खिड़की के पास बैठते हैं। " +
            "बाहर हवा पेड़ों को हिलाती है। एक छोटी घड़ी बीतते मिनटों को दिखाती है।"
    VoiceLanguage.FRENCH ->
        "La bibliothèque calme ouvre tôt le matin. " +
            "Les visiteurs choisissent un livre et s'assoient près de la fenêtre. " +
            "Dehors, le vent agite les arbres. Une petite horloge marque le passage des minutes."
}
