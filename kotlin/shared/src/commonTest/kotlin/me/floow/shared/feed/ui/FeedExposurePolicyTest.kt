package me.floow.shared.feed.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class FeedExposurePolicyTest {
    @Test
    fun overlayAndClippingBlockExposureWhileUncoveredOfflineNeedsNoNetwork() = runTest {
        fun accepts(vararg flags: Boolean) = canRecordFeedExposure(flags[0], flags[1], flags[2], flags[3], flags[4], flags[5])
        assertTrue(accepts(true, false, false, false, false, false))
        for (blocked in 0..5) {
            val flags = booleanArrayOf(true, false, false, false, false, false)
            flags[blocked] = !flags[blocked]
            assertFalse(accepts(*flags))
        }
        assertFalse(enoughFeedCardVisible(0f, 0f))
        assertFalse(enoughFeedCardVisible(100f, 49f))
        assertTrue(enoughFeedCardVisible(100f, 50f))

        var emitted = 0
        var shown = true
        launch { confirmFeedExposure({}, { shown }) { emitted++ } }
        runCurrent()
        advanceTimeBy(FEED_EXPOSURE_DWELL_MS - 1)
        shown = false
        advanceUntilIdle()
        assertEquals(0, emitted)

        shown = true
        launch { confirmFeedExposure({}, { shown }) { emitted++ } }
        advanceUntilIdle()
        assertEquals(1, emitted)
    }

    @Test
    fun hiddenOrReplacedEntryRequiresNewContinuousDwell() = runTest {
        var eligibleEntry: Long? = 1L
        val exposures = mutableListOf<Long>()
        suspend fun confirm(entry: Long) = confirmFeedExposure({}, { eligibleEntry == entry }) { exposures += entry }
        val firstEffect = launch { confirm(1L) }
        runCurrent()
        advanceTimeBy(FEED_EXPOSURE_DWELL_MS - 1)

        // The deck keys the effect by entry and eligibility. Covering the card
        // cancels the partial dwell, even when the same card becomes visible again.
        eligibleEntry = null
        firstEffect.cancelAndJoin()
        eligibleEntry = 1L
        launch { confirm(1L) }
        runCurrent()
        advanceTimeBy(FEED_EXPOSURE_DWELL_MS - 1)
        assertEquals(emptyList(), exposures)

        // A new top entry cannot satisfy the old effect's final-frame check.
        eligibleEntry = 2L
        launch { confirm(2L) }
        advanceUntilIdle()
        assertEquals(listOf(2L), exposures)
    }
}
