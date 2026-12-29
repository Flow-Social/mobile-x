package me.floow.uikit.viewer2

import androidx.compose.ui.graphics.Color
import me.floow.uikit.util.sheetUsesDarkStatusIcons
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetStatusBarContrastTest {
    @Test
    fun postAndCreateKeepTheRealBackdropAndAdjustNativeInkAsItDims() {
        fun usesDarkIcons(reveal: Float) = sheetUsesDarkStatusIcons(Color.White, true, 0.57f * reveal, null)
        assertTrue(usesDarkIcons(0f))
        assertTrue(usesDarkIcons(0.9f))
        assertFalse(usesDarkIcons(1f))
        assertTrue(usesDarkIcons(0f))
    }

    @Test
    fun actualSheetSurfaceOrBlackRootTakesPrecedenceOverPageColor() {
        assertFalse(sheetUsesDarkStatusIcons(Color.White, true, 0.2f, Color.Black))
        assertTrue(sheetUsesDarkStatusIcons(Color.Black, false, 0.32f, Color.White))
        assertFalse(sheetUsesDarkStatusIcons(Color.White, false, 0.57f, null))
        assertFalse(sheetUsesDarkStatusIcons(Color(0xFF131318), null, 0.57f, null))
    }
}
