package me.floow.uikit.chat.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import flow.core.uikit.generated.resources.Res
import flow.core.uikit.generated.resources.chat_delivery_failed
import flow.core.uikit.generated.resources.chat_delivery_read
import flow.core.uikit.generated.resources.chat_delivery_retry
import flow.core.uikit.generated.resources.chat_delivery_sending
import flow.core.uikit.generated.resources.chat_delivery_sent
import flow.core.uikit.generated.resources.status_checked
import flow.core.uikit.generated.resources.status_nochecked
import me.floow.assetboard.coreuikit.AssetIconsOutlinedErrorOutline
import me.floow.assetboard.coreuikit.AssetIconsOutlinedSchedule
import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
import me.floow.uikit.chat.model.formatChatClockTime
import me.floow.uikit.theme.ChetwodeBlue100
import me.floow.uikit.theme.FlowIconSize
import me.floow.uikit.theme.errorDark
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

// Even on a white image the lilac check and pale red error stay legible.
internal val ChatTimestampOverlayScrim = Color.Black.copy(alpha = 0.70f)

internal fun ColorScheme.deliveryStatusColor(
    status: ChatMessageDeliveryStatus,
    isRead: Boolean,
    isOverlay: Boolean,
): Color = when {
    status == ChatMessageDeliveryStatus.FAILED -> if (isOverlay) errorDark else error
    status == ChatMessageDeliveryStatus.SENT && isRead -> if (isOverlay) ChetwodeBlue100 else primary
    else -> if (isOverlay) Color.White else onSurfaceVariant
}

@Composable
fun MessageDeliveryStatusIcon(
    status: ChatMessageDeliveryStatus,
    isRead: Boolean,
    onRetryClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isOverlay: Boolean = false,
    animateSending: Boolean = false,
) {
    val iconModifier = modifier.size(FlowIconSize.Delivery)
    val tint = MaterialTheme.colorScheme.deliveryStatusColor(status, isRead, isOverlay)
    when (status) {
        ChatMessageDeliveryStatus.SENDING -> {
            val rotationModifier = if (animateSending) {
                val transition = rememberInfiniteTransition(label = "sending_transition")
                val rotation by transition.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
                    label = "sending_rotation",
                )
                Modifier.graphicsLayer { rotationZ = rotation }
            } else Modifier
            Icon(
                imageVector = AssetIconsOutlinedSchedule,
                contentDescription = stringResource(Res.string.chat_delivery_sending),
                tint = tint,
                modifier = iconModifier.then(rotationModifier),
            )
        }
        ChatMessageDeliveryStatus.FAILED -> {
            val retryLabel = stringResource(Res.string.chat_delivery_retry)
            val retryModifier = if (onRetryClick != null) {
                Modifier.clickable(onClickLabel = retryLabel, onClick = onRetryClick)
            } else Modifier
            Icon(
                imageVector = AssetIconsOutlinedErrorOutline,
                contentDescription = stringResource(Res.string.chat_delivery_failed),
                tint = tint,
                modifier = iconModifier.then(retryModifier),
            )
        }
        ChatMessageDeliveryStatus.SENT -> Icon(
            painter = painterResource(if (isRead) Res.drawable.status_checked else Res.drawable.status_nochecked),
            contentDescription = stringResource(
                if (isRead) Res.string.chat_delivery_read else Res.string.chat_delivery_sent,
            ),
            tint = tint,
            modifier = iconModifier,
        )
    }
}

@Deprecated(
    message = "Use MessageTimestampRow with isOverlay = true instead",
    replaceWith = ReplaceWith("MessageTimestampRow(formattedTime = formatChatClockTime(createdAtMillis), isOutgoing = isOutgoing, deliveryStatus = deliveryStatus, isReadByPeer = isRead, isOverlay = true, modifier = modifier)")
)
@Composable
fun ChatMediaClockOverlay(
    createdAtMillis: Long,
    isOutgoing: Boolean,
    modifier: Modifier = Modifier,
    deliveryStatus: ChatMessageDeliveryStatus = ChatMessageDeliveryStatus.SENT,
    isRead: Boolean = false,
) {
    MessageTimestampRow(
        formattedTime = formatChatClockTime(createdAtMillis),
        isOutgoing = isOutgoing,
        deliveryStatus = deliveryStatus,
        isReadByPeer = isRead,
        isOverlay = true,
        modifier = modifier,
    )
}

@Composable
private fun DeliveryStatusPreview(darkTheme: Boolean) {
    FlowPreview(darkTheme = darkTheme) {
        Column(
            modifier = Modifier.background(MaterialTheme.colorScheme.surface).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (isOverlay in listOf(false, true)) {
                Row(
                    modifier = Modifier
                        .background(if (isOverlay) ChatTimestampOverlayScrim else Color.Transparent)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MessageDeliveryStatusIcon(ChatMessageDeliveryStatus.SENDING, isRead = false, isOverlay = isOverlay)
                    MessageDeliveryStatusIcon(ChatMessageDeliveryStatus.SENT, isRead = false, isOverlay = isOverlay)
                    MessageDeliveryStatusIcon(ChatMessageDeliveryStatus.SENT, isRead = true, isOverlay = isOverlay)
                    MessageDeliveryStatusIcon(ChatMessageDeliveryStatus.FAILED, isRead = false, isOverlay = isOverlay)
                }
            }
        }
    }
}

@Preview
@Composable
private fun MessageDeliveryStatusIconPreview() = DeliveryStatusPreview(darkTheme = false)

@Preview
@Composable
private fun MessageDeliveryStatusIconDarkPreview() = DeliveryStatusPreview(darkTheme = true)
