package me.floow.uikit.viewer2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.initialViewerUsesDarkStatusIcons
import me.floow.uikit.components.media.viewer2.viewerBackdropOpacity
import me.floow.uikit.components.media.viewer2.viewerStatusFadeOpacity
import me.floow.uikit.components.media.viewer2.viewerStatusFadeTint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerStatusBarContrastTest {
    @Test
    fun edgeFadeIsInvisibleAtSourceAndSupportsEitherStableIconInk() {
        assertEquals(0f, viewerStatusFadeOpacity(0f), 0f)
        for (backdrop in listOf(0.18f, 0.3f, 0.6f, 1f)) {
            // Allow for the taper to have started farther down a tall status inset.
            val alpha = viewerStatusFadeOpacity(backdrop) * 0.86f
            val overBlack = viewerStatusFadeTint(darkIcons = true).copy(alpha = alpha).compositeOver(Color.Black)
            val overWhite = viewerStatusFadeTint(darkIcons = false).copy(alpha = alpha).compositeOver(Color.White)
            assertTrue((overBlack.luminance() + 0.05f) / 0.05f >= 5f)
            assertTrue(1.05f / (overWhite.luminance() + 0.05f) >= 5f)
        }
    }

    @Test
    fun incomingNativeInkTakesPrecedenceOverInferredThemeInk() {
        assertTrue(initialViewerUsesDarkStatusIcons(Color.Black, incomingUsesDarkIcons = true))
        assertFalse(initialViewerUsesDarkStatusIcons(Color.White, incomingUsesDarkIcons = false))
        assertTrue(initialViewerUsesDarkStatusIcons(Color.White, incomingUsesDarkIcons = null))
        assertFalse(initialViewerUsesDarkStatusIcons(Color.Black, incomingUsesDarkIcons = null))
    }

    @Test
    fun backDuringOpeningKeepsSameTransparencyAtHandoff() {
        val partial = viewerBackdropOpacity(ViewerPhase.Opening, 0.29f, 1f, 0f)
        val interruptedStart = viewerBackdropOpacity(ViewerPhase.Closing, 0f, partial, 0f)
        assertEquals(partial, interruptedStart, 0f)
        assertEquals(viewerStatusFadeOpacity(partial), viewerStatusFadeOpacity(interruptedStart), 0f)
        assertEquals(0f, viewerStatusFadeOpacity(viewerBackdropOpacity(ViewerPhase.Closing, 1f, partial, 0f)), 0f)
    }
}
