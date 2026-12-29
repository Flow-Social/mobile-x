package me.floow.app.push

import org.junit.Assert.assertEquals
import org.junit.Test

class RenderWithDurableReceiptTest {
    @Test
    fun renderIsNotDedupedUntilWorkManagerConfirmsEnqueue() {
        val actions = mutableListOf<String>()
        val first = renderWithDurableReceipt(false,
            render = { actions += "render"; RenderOutcome.Suppressed },
            enqueueReceipt = { actions += "enqueue_failed"; false },
            markRendered = { actions += "mark" })
        assertEquals(RenderOutcome.Suppressed, first)
        assertEquals(listOf("render", "enqueue_failed"), actions)
        actions.clear()
        renderWithDurableReceipt(false,
            render = { actions += "render"; RenderOutcome.Suppressed },
            enqueueReceipt = { actions += "enqueue_confirmed"; true },
            markRendered = { actions += "mark" })
        assertEquals(listOf("render", "enqueue_confirmed", "mark"), actions)
    }

    @Test
    fun rendererFailureNeverSuppressesFallback() {
        val actions = mutableListOf<String>()
        assertEquals(RenderOutcome.Failed, renderWithDurableReceipt(false,
            { RenderOutcome.Failed }, { actions += "ack"; true }, { actions += "mark" }))
        assertEquals(emptyList<String>(), actions)
    }

    @Test
    fun dedupedRetryStillEnqueuesAcknowledgement() {
        val actions = mutableListOf<String>()
        assertEquals(RenderOutcome.Suppressed, renderWithDurableReceipt(true,
            { error("must not render twice") }, { actions += "ack"; true }, { error("already marked") }))
        assertEquals(listOf("ack"), actions)
    }
}
