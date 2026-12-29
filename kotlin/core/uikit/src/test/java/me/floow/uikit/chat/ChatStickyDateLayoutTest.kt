package me.floow.uikit.chat

import androidx.compose.foundation.lazy.LazyListItemInfo
import me.floow.uikit.chat.model.PrimaryOutMessage
import me.floow.uikit.chat.states.ChatStickyDateLayout
import me.floow.uikit.chat.states.ChatTimelineItem
import me.floow.uikit.chat.states.resolveChatStickyDateLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatStickyDateLayoutTest {
    private val dayOne = ChatTimelineItem.MessageRow(
        dayStartMillis = 1L,
        message = PrimaryOutMessage(id = 101L, messageText = "First day", createdAtMillis = 1L),
    )
    private val dayTwo = ChatTimelineItem.DateHeader(2L)
    private val items = listOf(dayOne, dayTwo).associateBy { it.key }

    @Test
    fun forwardListPushesOldDayUntilNextHeaderHitsTop() {
        val old = resolveChatStickyDateLayout(
            listOf(Item(dayOne.key, offset = -43, size = 55), Item(dayTwo.key, offset = 12, size = 48)),
            items, false, 0, 360,
        )!!
        assertEquals(1L, old.dayStartMillis)
        assertEquals(-20f, old.translationY(chipHeightPx = 32f, revealProgress = 1f), 0f)
        val next = resolveChatStickyDateLayout(
            listOf(Item(dayOne.key, offset = -55, size = 55), Item(dayTwo.key, offset = 0, size = 48)),
            items, false, 0, 360,
        )
        assertEquals(ChatStickyDateLayout(2L, 0, null), next)
    }

    @Test
    fun reverseListUsesPhysicalTopWithBottomPaddingAndStaleIndices() {
        // After pagination the layout can briefly have old indices; the old key still names the same row.
        val atBoundary = resolveChatStickyDateLayout(
            listOf(Item(dayTwo.key, offset = 320, size = 48), Item(dayOne.key, offset = 368, size = 55)),
            items, true, -76, 368,
        )
        assertEquals(ChatStickyDateLayout(2L, 0, null), atBoundary)

        // Scrolling back across the same boundary restores the older day and reverses the push.
        val beforeBoundary = resolveChatStickyDateLayout(
            listOf(Item(dayTwo.key, offset = 301, size = 48), Item(dayOne.key, offset = 349, size = 55)),
            items, true, -148, 368,
        )!!
        assertEquals(ChatStickyDateLayout(1L, null, 19), beforeBoundary)
        assertEquals(-13f, beforeBoundary.translationY(32f, 1f), 0f)
    }

    @Test
    fun idleReturnsSameDividerToInlinePositionWithoutRelayout() {
        val date = ChatStickyDateLayout(2L, inlineTopPx = -20, nextHeaderTopPx = null)
        assertEquals(0f, date.translationY(32f, 1f), 0f)
        assertEquals(-10f, date.translationY(32f, 0.5f), 0f)
        assertEquals(-20f, date.translationY(32f, 0f), 0f)
    }

    @Test
    fun shortChatDoesNotPinAnUnreachedDivider() {
        val shortChat = resolveChatStickyDateLayout(
            listOf(Item(dayTwo.key, offset = 260, size = 48)),
            items, true, -88, 350,
        )
        assertNull(shortChat)
    }

    private data class Item(
        override val key: Any,
        override val offset: Int,
        override val size: Int,
    ) : LazyListItemInfo {
        override val index: Int = 99
        override val contentType: Any? = null
    }
}
