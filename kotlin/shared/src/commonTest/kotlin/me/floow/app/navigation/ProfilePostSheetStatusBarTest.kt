package me.floow.app.navigation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import me.floow.uikit.theme.SystemBarStyle
import me.floow.uikit.theme.SystemBarStyleController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfilePostSheetStatusBarTest {
    @Test
    fun tabsExposeBlackAsTheSameSheetAnimationMovesTheProfileAway() {
        fun coveredByBlack(reveal: Float) = mainContentClearsStatusBar(800.dp, 28.dp, reveal)
        assertFalse(coveredByBlack(0f))
        assertFalse(coveredByBlack(0.15f))
        assertTrue(coveredByBlack(0.25f))
        assertTrue(coveredByBlack(1f))
        assertFalse(coveredByBlack(0f))
    }

    @Test
    fun nestedPhotoUsesTheSheetAsItsBaseAndRestoresBothLowerStyles() {
        val controller = SystemBarStyleController()
        val profile = Any()
        val sheet = Any()
        val viewer = Any()
        val profileStyle = SystemBarStyle(
            statusBarColor = Color.Transparent,
            useDarkStatusBarIcons = true,
            navigationBarColor = Color.White,
            useDarkNavigationBarIcons = true,
        )
        val sheetStyle = SystemBarStyle(statusBarColor = Color.Transparent, useDarkStatusBarIcons = false)
        val viewerStyle = SystemBarStyle(useDarkStatusBarIcons = false, useDarkNavigationBarIcons = false)
        controller.update(profile, profileStyle)
        assertEquals(profileStyle, controller.styleBelow(sheet))
        controller.update(sheet, sheetStyle)
        val combinedSheet = profileStyle.copy(useDarkStatusBarIcons = false)
        assertEquals(combinedSheet, controller.styleBelow(viewer))
        controller.update(viewer, viewerStyle)
        assertEquals(combinedSheet, controller.styleBelow(viewer))
        assertEquals(profileStyle, controller.styleBelow(sheet))
        assertEquals(combinedSheet.copy(useDarkNavigationBarIcons = false), controller.overrideStyle)

        controller.remove(viewer)
        assertEquals(combinedSheet, controller.overrideStyle)
        controller.remove(sheet)
        assertEquals(profileStyle, controller.overrideStyle)
    }
}
