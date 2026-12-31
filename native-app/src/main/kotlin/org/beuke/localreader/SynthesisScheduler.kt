package org.beuke.localreader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Interactive Android TTS receives bounded preference over reading and file export. */
internal enum class SynthesisPriority { NORMAL, SYSTEM_TTS }

/**
 * Serializes access to the single native model and phonemizer. System requests can jump the normal
 * queue twice in succession, but the next queued normal request then wins. Waits are cancellable.
 */
internal class SynthesisScheduler {
    private val lock = Any()
    private val normal = ArrayDeque<Ticket>()
    private val interactive = ArrayDeque<Ticket>()
    private var active = false
    private var interactiveBurst = 0

    /** Acquire one native-call slot; always release it on completion, failure or cancellation. */
    suspend fun <T> withPermit(priority: SynthesisPriority, block: suspend () -> T): T {
        val ticket = enqueue(priority)
        return try {
            ticket.ready.await()
            currentCoroutineContext().ensureActive()
            block()
        } finally {
            finish(ticket)
        }
    }

    /** Dispatch completions outside the monitor, since resumption may execute immediately. */
    private fun enqueue(priority: SynthesisPriority): Ticket {
        val ticket = Ticket(priority)
        val immediate = synchronized(lock) {
            if (!active) {
                active = true
                ticket.granted = true
                true
            } else {
                queue(priority).addLast(ticket)
                false
            }
        }
        if (immediate) ticket.ready.complete(Unit)
        return ticket
    }

    /** Cancellation before and after the grant are both balanced under the same monitor. */
    private fun finish(ticket: Ticket) {
        val next = synchronized(lock) {
            if (ticket.granted) {
                ticket.granted = false
                chooseNext()
            } else {
                queue(ticket.priority).remove(ticket)
                null
            }
        }
        next?.ready?.complete(Unit)
    }

    /** Pick a bounded-priority, FIFO-within-class successor. Called only while locked. */
    private fun chooseNext(): Ticket? {
        val next = when {
            interactive.isNotEmpty() && (normal.isEmpty() || interactiveBurst < MAX_BURST) -> {
                if (normal.isNotEmpty()) interactiveBurst++ else interactiveBurst = 0
                interactive.removeFirst()
            }
            normal.isNotEmpty() -> {
                interactiveBurst = 0
                normal.removeFirst()
            }
            else -> null
        }
        active = next != null
        if (next == null) interactiveBurst = 0 else next.granted = true
        return next
    }

    private fun queue(priority: SynthesisPriority) =
        if (priority == SynthesisPriority.SYSTEM_TTS) interactive else normal

    private class Ticket(val priority: SynthesisPriority) {
        val ready = CompletableDeferred<Unit>()
        var granted = false
    }

    private companion object {
        const val MAX_BURST = 2
    }
}
