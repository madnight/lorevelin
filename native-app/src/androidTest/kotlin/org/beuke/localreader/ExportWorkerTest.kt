package org.beuke.localreader

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class ExportWorkerTest {
    @Test
    fun backgroundWorkerProducesValidWav() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.graph
        val article = runBlocking {
            app.library.add(
                ImportedArticle(
                    "Export worker fixture",
                    "Guten Morgen. Dies ist ein Test.",
                    VoiceLanguage.GERMAN,
                )
            )
        }
        val scenario = ActivityScenario.launch(ReaderActivity::class.java)
        try {
            instrumentation.runOnMainSync { app.export.start(article) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
            while (
                System.nanoTime() < deadline &&
                    app.export.state.value !is ExportState.Ready &&
                    app.export.state.value !is ExportState.Failed
            ) Thread.sleep(150)
            val state = app.export.state.value
            assertTrue(state.toString(), state is ExportState.Ready)
            val ready = state as ExportState.Ready
            val header =
                ready.file.inputStream().use { stream ->
                    ByteArray(44).also { check(stream.read(it) == 44) }
                }
            assertEquals("RIFF", header.copyOfRange(0, 4).toString(Charsets.US_ASCII))
            assertTrue(ready.file.length() > 2400)
        } finally {
            instrumentation.runOnMainSync { app.export.cancel() }
            scenario.close()
        }
    }
}
