package me.floow.uikit.viewer2

import androidx.compose.ui.geometry.Rect
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.computeCropRectInBounds
import me.floow.uikit.components.media.viewer2.profilePhotoFlightFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePhotoFlightFrameTest {
    private val avatar = Rect(302f, 230f, 418f, 346f)
    private val portrait = Rect(0f, 80f, 720f, 1360f)
    private val landscape = Rect(0f, 540f, 720f, 900f)

    @Test
    fun profilePhotoRemainsItsOwnAspectWhileCroppingAndFitting() {
        for (opened in listOf(portrait, landscape)) {
            val aspect = opened.width / opened.height
            for (progress in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val frame = profilePhotoFlightFrame(ViewerPhase.Opening, progress, opened, avatar, aspect, null, null, 1f)
                assertEquals(aspect, frame.bitmap.width / frame.bitmap.height, 0.001f)
                assertEquals(frame.viewport.center.x, frame.bitmap.center.x, 0.001f)
                assertEquals(frame.viewport.center.y, frame.bitmap.center.y, 0.001f)
            }
            val first = profilePhotoFlightFrame(ViewerPhase.Opening, 0f, opened, avatar, aspect, null, null, 1f)
            val last = profilePhotoFlightFrame(ViewerPhase.Opening, 1f, opened, avatar, aspect, null, null, 1f)
            assertEquals(avatar, first.viewport)
            assertEquals(computeCropRectInBounds(avatar, aspect), first.bitmap)
            assertEquals(0f, first.outsideShapeAlpha, 0f)
            assertEquals(opened, last.viewport)
            assertEquals(opened, last.bitmap)
            assertEquals(1f, last.outsideShapeAlpha, 0f)
        }
    }

    @Test
    fun quickBackStartsFromExactOpeningFrameAndReturnsToSameAvatar() {
        val aspect = landscape.width / landscape.height
        val interrupt = 0.37f
        val before = profilePhotoFlightFrame(ViewerPhase.Opening, interrupt, landscape, avatar, aspect, null, null, 1f)
        val immediatelyAfter = profilePhotoFlightFrame(
            ViewerPhase.Closing, 0f, landscape, avatar, aspect, before.viewport, before.bitmap, interrupt,
        )
        val returned = profilePhotoFlightFrame(
            ViewerPhase.Closing, 1f, landscape, avatar, aspect, before.viewport, before.bitmap, interrupt,
        )
        assertEquals(before, immediatelyAfter)
        assertEquals(avatar, returned.viewport)
        assertEquals(computeCropRectInBounds(avatar, aspect), returned.bitmap)
        assertEquals(0f, returned.outsideShapeAlpha, 0f)
    }

    @Test
    fun offscreenAvatarUsesCenteredFallbackWithoutStaleMaskOrBounds() {
        val aspect = portrait.width / portrait.height
        val opening = profilePhotoFlightFrame(ViewerPhase.Opening, 0f, portrait, null, aspect, null, null, 1f)
        val closing = profilePhotoFlightFrame(ViewerPhase.Closing, 1f, portrait, null, aspect, portrait, null, 1f)
        assertEquals(1f, opening.outsideShapeAlpha, 0f)
        assertEquals(1f, closing.outsideShapeAlpha, 0f)
        assertEquals(0f, opening.opacity, 0f)
        assertEquals(0f, closing.opacity, 0f)
        assertEquals(portrait.center, closing.viewport.center)
        assertTrue(closing.viewport.width < portrait.width)
    }
}
