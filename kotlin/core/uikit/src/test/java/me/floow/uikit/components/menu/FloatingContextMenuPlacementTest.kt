package me.floow.uikit.components.menu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingContextMenuPlacementTest {
    private val viewport = Rect(0f, 28f, 400f, 700f)
    private val safeBounds = Rect(24f, 40f, 376f, 688f)
    private val menuSize = IntSize(240, 145)

    @Test fun leftColumnFitsBelowAndRespectsHorizontalSafeInsets() {
        val placement = placement(Rect(10f, 110f, 185f, 300f))

        assertEquals(IntOffset(24, 308), placement.offset)
        assertEquals(0f, placement.pivot.pivotFractionY, 0f)
    }

    @Test fun lowerRightColumnFlipsAboveAndStaysInsideTheWindow() {
        val placement = placement(Rect(212f, 522f, 394f, 699f))

        assertEquals(IntOffset(136, 369), placement.offset)
        assertEquals(1f, placement.pivot.pivotFractionY, 0f)
        assertTrue(placement.pivot.pivotFractionX > 0.5f)
    }

    @Test fun tallMessageKeepsTapBasedPlacementAndAnAbsentAnchorCenters() {
        val placement = placement(Rect(24f, 50f, 200f, 650f), tap = Offset(95f, 300f))
        val centered = placement(null)

        assertEquals(IntOffset(24, 308), placement.offset)
        assertEquals(IntOffset(80, 292), centered.offset)
    }

    @Test fun foregroundLiftsAndScalesButFitsNearClippedEdges() {
        val centered = Rect(75f, 200f, 255f, 400f)
        val lifted = checkNotNull(fitFloatingMenuForeground(centered, viewport, liftPx = 3f, marginPx = 6f))
        val clipped = checkNotNull(
            fitFloatingMenuForeground(Rect(205f, 625f, 405f, 825f), viewport, liftPx = 3f, marginPx = 6f)
        )

        assertEquals(centered.center.y - 3f, lifted.center.y, 0.01f)
        assertEquals(centered.width * 1.025f, lifted.width, 0.01f)
        assertTrue(clipped.right <= viewport.right - 6f)
        assertTrue(clipped.bottom <= viewport.bottom - 6f)
        assertTrue(clipped.left >= viewport.left + 6f)
        assertNotNull(fitFloatingMenuForeground(Rect(-40f, -60f, 475f, 900f), viewport, 3f, 6f))
    }

    private fun placement(anchor: Rect?, tap: Offset? = null) = placeFloatingContextMenu(
        safeBounds = safeBounds,
        viewport = viewport,
        anchorRect = anchor,
        settledAnchorRect = null,
        menuSize = menuSize,
        gapPx = 8f,
        alignToRight = null,
        tapOffset = tap,
    )
}
