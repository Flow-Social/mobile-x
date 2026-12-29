package me.floow.app.push

/**
 * Never mark a delivery as deduped merely because an enqueue was offered.
 * A renderer failure deliberately leaves the server free to retry/fallback.
 */
internal fun renderWithDurableReceipt(
    alreadyRendered: Boolean,
    render: () -> RenderOutcome,
    enqueueReceipt: () -> Boolean,
    markRendered: () -> Unit,
): RenderOutcome {
    if (alreadyRendered) {
        enqueueReceipt()
        return RenderOutcome.Suppressed
    }
    val outcome = render()
    if (outcome != RenderOutcome.Failed && enqueueReceipt()) markRendered()
    return outcome
}
