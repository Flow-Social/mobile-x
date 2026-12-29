package me.floow.uikit.chat

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import me.floow.uikit.chat.components.ChatTimestampOverlayScrim
import me.floow.uikit.chat.components.deliveryStatusColor
import me.floow.uikit.chat.model.ChatImageItem
import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
import me.floow.uikit.chat.model.ImageMessage
import me.floow.uikit.chat.model.PrimaryOutMessage
import me.floow.uikit.chat.model.isReadByPeer
import me.floow.uikit.theme.errorDark
import me.floow.uikit.theme.errorLight
import me.floow.uikit.theme.onSurfaceVariantDark
import me.floow.uikit.theme.onSurfaceVariantLight
import me.floow.uikit.theme.primaryDark
import me.floow.uikit.theme.primaryLight
import me.floow.uikit.theme.surfaceDark
import me.floow.uikit.theme.surfaceLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDeliveryStatusTest {
    @Test
    fun readRequiresSendConfirmationAndARealPeerReceipt() {
        val sent = PrimaryOutMessage(id = 42L, messageText = "Hi", createdAtMillis = 0L)
        assertFalse(sent.isReadByPeer(0L))
        assertFalse(sent.isReadByPeer(41L))
        assertTrue(sent.isReadByPeer(42L))
        assertTrue(sent.isReadByPeer(43L))
        assertFalse(sent.copy(id = -1L).isReadByPeer(43L))
        assertFalse(sent.copy(deliveryStatus = ChatMessageDeliveryStatus.SENDING).isReadByPeer(43L))
        assertFalse(sent.copy(deliveryStatus = ChatMessageDeliveryStatus.FAILED).isReadByPeer(43L))
    }

    @Test
    fun albumIsReadOnlyAfterEveryImage() {
        val album = ImageMessage(
            id = 41L,
            createdAtMillis = 0L,
            groupId = "album",
            images = listOf(ChatImageItem(41L), ChatImageItem(43L)),
        )
        assertFalse(album.isReadByPeer(42L))
        assertTrue(album.isReadByPeer(43L))
        assertFalse(album.copy(images = listOf(ChatImageItem(41L), ChatImageItem(-1L))).isReadByPeer(43L))
    }

    @Test
    fun allStatusGlyphsContrastOnLightDarkSelectedAndOverlaySurfaces() {
        val light = lightColorScheme(
            primary = primaryLight, error = errorLight, surface = surfaceLight, onSurfaceVariant = onSurfaceVariantLight,
        )
        val dark = darkColorScheme(
            primary = primaryDark, error = errorDark, surface = surfaceDark, onSurfaceVariant = onSurfaceVariantDark,
        )
        val states = listOf(
            ChatMessageDeliveryStatus.SENDING to false,
            ChatMessageDeliveryStatus.SENT to false,
            ChatMessageDeliveryStatus.SENT to true,
            ChatMessageDeliveryStatus.FAILED to false,
        )
        val whiteImageUnderScrim = ChatTimestampOverlayScrim.compositeOver(Color.White)
        val blackImageUnderScrim = ChatTimestampOverlayScrim.compositeOver(Color.Black)
        for ((colors, backdrop) in listOf(light to Color(0xFFF6F6F6), dark to Color(0xFF121217))) {
            val selected = colors.primary.copy(alpha = 0.08f).compositeOver(colors.surface)
            for ((status, isRead) in states) {
                val standard = colors.deliveryStatusColor(status, isRead, isOverlay = false)
                for (background in listOf(colors.surface, selected, backdrop)) {
                    assertTrue("Status glyph must contrast on its canvas", contrast(standard, background) >= 3f)
                }
                val overlay = colors.deliveryStatusColor(status, isRead, isOverlay = true)
                assertTrue(contrast(overlay, whiteImageUnderScrim) >= 4.5f)
                assertTrue(contrast(overlay, blackImageUnderScrim) >= 4.5f)
            }
            for (isOverlay in listOf(false, true)) {
                val sent = colors.deliveryStatusColor(ChatMessageDeliveryStatus.SENT, false, isOverlay)
                val read = colors.deliveryStatusColor(ChatMessageDeliveryStatus.SENT, true, isOverlay)
                assertNotEquals(sent, read)
                assertEquals(sent, colors.deliveryStatusColor(ChatMessageDeliveryStatus.SENDING, true, isOverlay))
                assertEquals(
                    colors.deliveryStatusColor(ChatMessageDeliveryStatus.FAILED, false, isOverlay),
                    colors.deliveryStatusColor(ChatMessageDeliveryStatus.FAILED, true, isOverlay),
                )
            }
        }
    }

    private fun contrast(foreground: Color, background: Color): Float {
        val front = foreground.luminance()
        val back = background.luminance()
        return (maxOf(front, back) + 0.05f) / (minOf(front, back) + 0.05f)
    }
}
