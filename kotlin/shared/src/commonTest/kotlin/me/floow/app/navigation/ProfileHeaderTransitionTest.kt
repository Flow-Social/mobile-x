package me.floow.app.navigation

import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProfileHeaderTransitionTest {
    private val chatName = Rect(48f, 12f, 184f, 32f)
    private val profileName = Rect(82f, 278f, 246f, 318f)

    @Test
    fun labelFramesMatchActualEndpointsAndKeepGlyphProportions() {
        val start = profileHeaderLabelFrame(chatName, profileName, 0f)
        val middle = profileHeaderLabelFrame(chatName, profileName, 0.5f)
        val finish = profileHeaderLabelFrame(chatName, profileName, 1f)

        assertEquals(chatName, start.outgoing)
        assertEquals(1f, start.outgoingAlpha)
        assertEquals(0f, start.incomingAlpha)
        assertEquals(profileName, finish.incoming)
        assertEquals(0f, finish.outgoingAlpha)
        assertEquals(1f, finish.incomingAlpha)
        assertEquals(middle.outgoing.center.x, middle.incoming.center.x, 0.01f)
        assertEquals(middle.outgoing.center.y, middle.incoming.center.y, 0.01f)
        assertEquals((chatName.center.y + profileName.center.y) / 2f, middle.incoming.center.y, 0.01f)
        assertEquals(chatName.width / chatName.height, middle.outgoing.width / middle.outgoing.height, 0.001f)
        assertEquals(profileName.width / profileName.height, middle.incoming.width / middle.incoming.height, 0.001f)
        assertTrue(middle.outgoingAlpha + middle.incomingAlpha < 1f)
    }

    @Test
    fun aCancelledBackSwipeRestoresTheStartingProfileLabel() {
        val atRest = profileHeaderLabelFrame(chatName, profileName, 1f)
        val travelDuringCancelledSwipe = listOf(1f, 0.85f, 0.5f, 0.28f, 0.5f, 0.85f, 1f)
        val frames = travelDuringCancelledSwipe.map { profileHeaderLabelFrame(chatName, profileName, it) }
        assertEquals(frames, frames.asReversed())
        assertEquals(atRest, frames.last())
    }
}
