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
}
