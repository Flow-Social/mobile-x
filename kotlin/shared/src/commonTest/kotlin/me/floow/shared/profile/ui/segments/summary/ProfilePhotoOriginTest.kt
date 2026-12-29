package me.floow.shared.profile.ui.segments.summary

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfilePhotoOriginTest {
    private val avatar = Rect(100f, 220f, 250f, 370f)
    private val viewer = Size(400f, 800f)

    @Test
    fun photoOriginUsesTheFullscreenWindowCoordinates() {
        val windowOffset = Offset(-21f, -35f)
        assertEquals(
            Rect(79f, 185f, 229f, 335f),
            profilePhotoBoundsInViewer(avatar, avatar, windowOffset, viewer),
        )
    }

    @Test
    fun clippedOrUnavailableAvatarDoesNotProvideAStaleCloseTarget() {
        val clipped = Rect(100f, 250f, 250f, 370f)
        assertNull(profilePhotoBoundsInViewer(avatar, clipped, Offset.Zero, viewer))
        assertNull(profilePhotoBoundsInViewer(avatar, avatar, Offset(0f, -300f), viewer))
        assertNull(profilePhotoBoundsInViewer(avatar, avatar, Offset.Unspecified, viewer))
    }
}
