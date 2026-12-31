package org.beuke.localreader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SynthesisSchedulerTest {
    @Test
    fun systemRequestsMayPassNormalWaitersButCannotStarveThem() = runBlocking {
        val scheduler = SynthesisScheduler()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(SynthesisPriority.NORMAL) { release.await() }
        }
        val normal = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(SynthesisPriority.NORMAL) { order.add("normal") }
        }
        val interactive = List(3) { i ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                scheduler.withPermit(SynthesisPriority.SYSTEM_TTS) { order.add("system$i") }
            }
        }
        assertTrue(order.isEmpty())
        release.complete(Unit)
        normal.join()
        interactive.forEach { it.join() }
        assertEquals(listOf("system0", "system1", "normal", "system2"), order)
    }

    @Test
    fun cancellationOfAWaitingRequestDoesNotConsumeThePermit() = runBlocking {
        val scheduler = SynthesisScheduler()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(SynthesisPriority.NORMAL) { release.await() }
        }
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(SynthesisPriority.SYSTEM_TTS) { fail("Cancelled waiter ran") }
        }
        val normal = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(SynthesisPriority.NORMAL) { order.add("normal") }
        }
        waiting.cancelAndJoin()
        release.complete(Unit)
        normal.join()
        assertEquals(listOf("normal"), order)
    }

    @Test
    fun cancellingAnOwnerReleasesThePermit() = runBlocking {
        val scheduler = SynthesisScheduler()
        val release = CompletableDeferred<Unit>()
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(SynthesisPriority.NORMAL) { release.await() }
        }
        owner.cancelAndJoin()
        assertEquals(42, scheduler.withPermit(SynthesisPriority.SYSTEM_TTS) { 42 })
    }
    @Test
    fun reclamationDoesNotCloseBetweenPartsOrDuringBackpressure() = runBlocking {
        val scheduler = SynthesisScheduler()
        val writing = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withActivity {
                scheduler.withPermit(SynthesisPriority.NORMAL) { Unit }
                writing.complete(Unit)
                resume.await()
                scheduler.withPermit(SynthesisPriority.NORMAL) { Unit }
            }
        }
        writing.await()
        assertFalse(scheduler.tryWithIdlePermit { fail("Active request was reclaimed") })
        resume.complete(Unit)
        request.join()
        assertTrue(scheduler.tryWithIdlePermit { Unit })
    }

    @Test
    fun idleReclamationDoesNotLeapfrogQueuedSynthesis() = runBlocking {
        val scheduler = SynthesisScheduler()
        val busy = CompletableDeferred<Unit>()
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withActivity {
                scheduler.withPermit(SynthesisPriority.NORMAL) { busy.await() }
            }
        }
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withActivity {
                scheduler.withPermit(SynthesisPriority.SYSTEM_TTS) { Unit }
            }
        }
        assertFalse(scheduler.tryWithIdlePermit { fail("Queued request was reclaimed") })
        busy.complete(Unit)
        owner.join()
        waiting.join()
        assertTrue(scheduler.tryWithIdlePermit { Unit })
    }

    @Test
    fun newlyArrivingSystemTtsWaitsForReclamationToFinish() = runBlocking {
        val scheduler = SynthesisScheduler()
        val resume = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val reclamation = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(scheduler.tryWithIdlePermit {
                order.add("close")
                resume.await()
                order.add("closed")
            })
        }
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withActivity {
                scheduler.withPermit(SynthesisPriority.SYSTEM_TTS) { order.add("reopen") }
            }
        }
        assertEquals(listOf("close"), order)
        resume.complete(Unit)
        reclamation.join()
        request.join()
        assertEquals(listOf("close", "closed", "reopen"), order)
    }

    @Test
    fun cancellationReleasesActivityAndIdleReservation() = runBlocking {
        val scheduler = SynthesisScheduler()
        val gate = CompletableDeferred<Unit>()
        val work = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withActivity { gate.await() }
        }
        assertFalse(scheduler.tryWithIdlePermit { fail("Unfinished activity was reclaimed") })
        work.cancelAndJoin()
        val reclamation = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.tryWithIdlePermit { gate.await() }
        }
        reclamation.cancelAndJoin()
        assertTrue(scheduler.tryWithIdlePermit { Unit })
        assertEquals(42, scheduler.withPermit(SynthesisPriority.SYSTEM_TTS) { 42 })
    }

}
