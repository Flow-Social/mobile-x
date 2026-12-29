package me.floow.uikit.components.menu

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingOverflowMenuPlacementTest {
    @Test fun rightAlignedMenuFitsBesideTheCutout() {
        assertEquals(IntOffset(110, 110), place(IntRect(327, 60, 371, 102), rtl = false))
    }

    @Test fun rtlAnchorUsesTheLeftEdgeAndFlipsAboveTheBottomBar() {
        assertEquals(IntOffset(20, 448), place(IntRect(17, 600, 61, 644), rtl = true))
    }

    @Test fun unusuallyLargeContentDoesNotCrashInASmallWindow() {
        assertEquals(IntOffset(20, 36), place(IntRect(10, 60, 54, 102), rtl = true, menu = IntSize(580, 770)))
    }

    private fun place(anchor: IntRect, rtl: Boolean, menu: IntSize = IntSize(240, 144)) = placeFloatingOverflowMenu(
        anchorBounds = anchor,
        windowSize = IntSize(390, 680),
        menuSize = menu,
        leftInset = 8,
        topInset = 24,
        rightInset = 28,
        bottomInset = 28,
        margin = 12,
        gapPx = 8f,
        alignToRight = !rtl,
    )
}
