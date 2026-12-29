package me.floow.shared.feed.ui

import kotlinx.coroutines.delay

internal const val FEED_EXPOSURE_DWELL_MS = 180L

internal fun enoughFeedCardVisible(cardArea: Float, clippedArea: Float): Boolean =
    cardArea.isFinite() && cardArea > 0f && clippedArea.isFinite() && clippedArea >= cardArea * 0.5f


internal fun canRecordFeedExposure(
    routeVisible: Boolean,
    viewer: Boolean,
    imageGrid: Boolean,
    postActions: Boolean,
    confirmation: Boolean,
    overflow: Boolean,
): Boolean = routeVisible && !viewer && !imageGrid && !postActions && !confirmation && !overflow

internal suspend fun confirmFeedExposure(awaitFrame: suspend () -> Unit, stillEligible: () -> Boolean, onShown: () -> Unit) {
    awaitFrame()
    if (!stillEligible()) return
    delay(FEED_EXPOSURE_DWELL_MS)
    awaitFrame()
    if (stillEligible()) onShown()
}
