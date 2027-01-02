package org.beuke.localreader

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ExportSaveTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun cancellationAfterFileConsumptionDoesNotResurrectReadyState() = runTest {
        val file = folder.newFile("finished.wav").apply { writeText("audio") }
        val ready = ExportState.Ready("Fixture", file)
        var state: ExportState = ExportState.Saving(ready.title)
        val io = QueuedIo()
        val destination = folder.newFile("saved.wav")
        val job = launch {
            saveCompletedExport(
                ready, io, { file.copyTo(destination, overwrite = true) },
            ) { state = it }
        }
        runCurrent()
        io.runNext()
        assertFalse(file.exists())
        assertEquals("audio", destination.readText())
        // The IO block committed, but its result has not returned to the calling dispatcher.
        assertFalse(job.isCompleted)
        job.cancel()
        runCurrent()
        assertTrue(job.isCancelled)
        assertSame(ExportState.Idle, state)
    }

    @Test
    fun cancellationBeforeCopyLeavesTheCompletedExportAvailable() = runTest {
        val file = folder.newFile("retained.wav")
        val ready = ExportState.Ready("Fixture", file)
        var state: ExportState = ExportState.Saving(ready.title)
        val io = QueuedIo()
        val job = launch {
            saveCompletedExport(ready, io, { fail("Cancelled copy ran") }) { state = it }
        }
        runCurrent()
        job.cancel()
        io.runNext()
        runCurrent()
        assertTrue(job.isCancelled)
        assertTrue(file.exists())
        assertEquals(ready, state)
    }

    @Test
    fun workObservationFromBeforeSaveCannotResurrectConsumedFileAfterReturningIdle() {
        val gate = ExportObservationGate()
        val before = gate.capture() // Observer started while Idle.
        gate.invalidate() // Enqueue.
        gate.invalidate() // Save, and eventually return to Idle.
        assertFalse(gate.isCurrent(before))
        assertTrue(gate.isCurrent(gate.capture()))
    }

    @Test
    fun pendingOutputAndActiveJobsCannotStartAnotherExport() {
        val file = folder.newFile("pending.wav")
        assertTrue(ExportState.Idle.canStartExport())
        assertTrue(ExportState.Failed("error").canStartExport())
        assertFalse(ExportState.Running("Article", 0, 1).canStartExport())
        assertFalse(ExportState.Ready("Article", file).canStartExport())
        assertFalse(ExportState.Saving("Article").canStartExport())
    }

    /** Controlled dispatcher models the real cross-dispatcher cancellation boundary without sleeps. */
    private class QueuedIo : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.addLast(block)
        }

        fun runNext() = queue.removeFirst().run()
    }
}
