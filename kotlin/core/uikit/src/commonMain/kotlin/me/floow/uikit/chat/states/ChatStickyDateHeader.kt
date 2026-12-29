package me.floow.uikit.chat.states

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import me.floow.uikit.chat.components.DateSeparator

private val DateRowInset = 8.dp
private val DateChipSlotHeight = 32.dp

internal data class ChatStickyDateLayout(
    val dayStartMillis: Long,
    val inlineTopPx: Int?,
    val nextHeaderTopPx: Int?,
) {
    fun translationY(chipHeightPx: Float, revealProgress: Float): Float =
        if (inlineTopPx != null) {
            // While the real divider still intersects the top, hand it back in place on idle.
            inlineTopPx * (1f - revealProgress)
        } else {
            nextHeaderTopPx?.let { (it - chipHeightPx).coerceAtMost(0f) } ?: 0f
        }
}

internal fun resolveChatStickyDateLayout(
    visibleItems: List<LazyListItemInfo>,
    itemsByKey: Map<Any, ChatTimelineItem>,
    isReverseLayout: Boolean,
    viewportStartOffset: Int,
    viewportEndOffset: Int,
): ChatStickyDateLayout? {
    var activeItem: ChatTimelineItem? = null
    var activeTop = 0
    var nextHeaderTop: Int? = null
    for (info in visibleItems) {
        // Lazy indices and offsets are in list order, not physical order in reverseLayout.
        val top = if (isReverseLayout) viewportEndOffset - info.offset - info.size
        else info.offset - viewportStartOffset
        // Indices can point to a different date while the LazyColumn is remeasuring a new page.
        val item = itemsByKey[info.key] ?: continue
        if (top <= 0 && top + info.size > 0) {
            activeItem = item
            activeTop = top
        } else if (top > 0 && item is ChatTimelineItem.DateHeader &&
            (nextHeaderTop == null || top < nextHeaderTop)
        ) {
            nextHeaderTop = top
        }
    }
    return when (val item = activeItem) {
        is ChatTimelineItem.DateHeader -> ChatStickyDateLayout(item.dayStartMillis, activeTop, nextHeaderTop)
        is ChatTimelineItem.MessageRow -> ChatStickyDateLayout(item.dayStartMillis, null, nextHeaderTop)
        null -> null
    }
}

internal class ChatStickyDateState(
    val layout: State<ChatStickyDateLayout?>,
    val revealProgress: State<Float>,
)

@Composable
internal fun rememberChatStickyDateState(
    listState: LazyListState,
    timelineItems: List<ChatTimelineItem>,
    isReverseLayout: Boolean,
): ChatStickyDateState {
    val itemsByKey = remember(timelineItems) { timelineItems.associateBy { it.key } }
    val layout = remember(listState, itemsByKey, isReverseLayout) {
        derivedStateOf {
            val info = listState.layoutInfo
            resolveChatStickyDateLayout(
                info.visibleItemsInfo, itemsByKey, isReverseLayout,
                info.viewportStartOffset, info.viewportEndOffset,
            )
        }
    }
    var isRevealed by remember(listState) { mutableStateOf(false) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling) delay(1250L)
            isRevealed = scrolling
        }
    }
    val progress = animateFloatAsState(
        targetValue = if (isRevealed) 1f else 0f,
        animationSpec = tween(if (isRevealed) 130 else 180),
        label = "Chat date visibility",
    )
    return remember(layout, progress) { ChatStickyDateState(layout, progress) }
}

@Composable
internal fun ChatInFlowDateHeader(
    dayStartMillis: Long,
    stickyDate: ChatStickyDateState,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().padding(vertical = DateRowInset)) {
        ChatDateChip(
            text = getDateSeparatorText(dayStartMillis),
            modifier = Modifier.drawWithContent {
                if (stickyDate.revealProgress.value == 0f ||
                    stickyDate.layout.value?.dayStartMillis != dayStartMillis
                ) {
                    drawContent()
                }
            },
        )
    }
}

@Composable
internal fun ChatStickyDateHeader(state: ChatStickyDateState, modifier: Modifier = Modifier) {
    // Read just the day in composition. Pixel motion stays in the drawing/layer phase.
    val activeDay by remember(state) {
        derivedStateOf { state.layout.value?.dayStartMillis.takeIf { state.revealProgress.value > 0f } }
    }
    val day = activeDay ?: return
    Box(modifier.clipToBounds().clearAndSetSemantics {}.padding(top = DateRowInset)) {
        ChatDateChip(
            text = getDateSeparatorText(day),
            modifier = Modifier
                .drawWithContent {
                    val clipTop = if (state.layout.value?.inlineTopPx == null) 0f else -DateRowInset.toPx()
                    clipRect(top = clipTop) { this@drawWithContent.drawContent() }
                }
                .graphicsLayer {
                    val layout = state.layout.value?.takeIf { it.dayStartMillis == day }
                    val progress = state.revealProgress.value
                    alpha = when {
                        layout == null -> 0f
                        layout.inlineTopPx != null -> 1f
                        else -> progress
                    }
                    translationY = layout?.translationY(size.height, progress) ?: 0f
                },
        )
    }
}

@Composable
private fun ChatDateChip(text: String, modifier: Modifier) {
    Box(
        modifier = Modifier.fillMaxWidth().height(DateChipSlotHeight),
        contentAlignment = Alignment.TopCenter,
    ) {
        DateSeparator(text, modifier)
    }
}
