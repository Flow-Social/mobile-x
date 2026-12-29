package me.floow.uikit.chat.common

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import flow.core.uikit.generated.resources.Res
import flow.core.uikit.generated.resources.nav_back_icon
import me.floow.uikit.components.avatar.NetworkAvatar
import me.floow.uikit.components.media.FlowImageSource
import me.floow.uikit.components.topbar.topBarContentInsets
import org.jetbrains.compose.resources.painterResource

@Composable
fun ChatHeaderBar(
	title: String,
	subtitle: String?,
	avatarSource: FlowImageSource,
	showAvatar: Boolean = true,
	isSavedMessages: Boolean,
	onBackClick: () -> Unit,
	onHeaderClick: (() -> Unit)? = null,
	onTrailingClick: (() -> Unit)? = null,
	avatarPainter: Painter? = null,
	dividerColor: Color? = null,
	modifier: Modifier = Modifier,
	trailingMenu: (@Composable () -> Unit)? = null,
	avatarModifier: Modifier = Modifier,
	nameModifier: Modifier = Modifier,
	statusModifier: Modifier = Modifier,
) {
	Column(
		modifier = modifier
			.fillMaxWidth()
			.background(MaterialTheme.colorScheme.surface),
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.height(64.dp)
				.topBarContentInsets(start = 6.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Box(
				modifier = Modifier
					.size(FlowIconSize.Control).clip(CircleShape)
					.clickable(onClick = onBackClick),
				contentAlignment = Alignment.Center,
			) {
				Icon(
					painter = painterResource(Res.drawable.nav_back_icon),
					contentDescription = null,
					modifier = Modifier.size(FlowIconSize.TopBar),
				)
			}
			Spacer(Modifier.width(6.dp))
			Row(
				modifier = Modifier
					.weight(1f)
					.then(if (onHeaderClick != null) Modifier.clickable(onClick = onHeaderClick) else Modifier),
				verticalAlignment = Alignment.CenterVertically,
			) {
				if (showAvatar && (!isSavedMessages || avatarPainter != null)) {
					if (avatarPainter != null) {
						if (isSavedMessages) {
							Box(
								modifier = Modifier
									.size(42.dp)
									.clip(CircleShape)
									.background(MaterialTheme.colorScheme.primary),
								contentAlignment = Alignment.Center,
							) {
								Icon(
									painter = avatarPainter,
									contentDescription = null,
									tint = MaterialTheme.colorScheme.onPrimary,
									modifier = Modifier.size(FlowIconSize.Default),
								)
							}
						} else {
							Image(
								painter = avatarPainter,
								contentDescription = null,
								modifier = Modifier
									.size(42.dp)
									.clip(CircleShape),
							)
						}
					} else {
						NetworkAvatar(
							name = title,
							imageSource = avatarSource,
							modifier = avatarModifier,
							size = 42.dp,
							shape = CircleShape,
						)
					}
					Spacer(Modifier.width(8.dp))
				}
				Column(modifier = Modifier.weight(1f)) {
					Text(
						text = title,
						modifier = nameModifier,
						style = MaterialTheme.typography.titleMedium.copy(
							fontWeight = FontWeight.Medium,
							fontSize = 18.sp,
						),
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
					subtitle?.takeIf(String::isNotBlank)?.let {
						Row(modifier = statusModifier, verticalAlignment = Alignment.CenterVertically) {
							Text(
								text = it,
								style = MaterialTheme.typography.bodyMedium.copy(
									fontWeight = FontWeight.Medium,
									fontSize = 13.sp,
								),
								color = MaterialTheme.colorScheme.onSurfaceVariant,
								maxLines = 1,
								overflow = TextOverflow.Ellipsis,
							)
							if ("печатает" in it.lowercase()) {
								Spacer(Modifier.width(6.dp))
								ChatTypingDots()
							}
						}
					}
				}
			}
			if (onTrailingClick != null) {
				Box {
					me.floow.uikit.components.buttons.SolidOvalIconButton(onClick = onTrailingClick) {
						Icon(
							imageVector = me.floow.assetboard.coreuikit.AssetIconsFilledMoreVert,
							contentDescription = "Меню чата",
							modifier = Modifier.size(FlowIconSize.TopBar),
						)
					}
					trailingMenu?.invoke()
				}
			}
		}
		HorizontalDivider(color = dividerColor ?: MaterialTheme.colorScheme.outlineVariant)
	}
}

@Composable
fun ChatHeaderBar(
	title: String,
	subtitle: String?,
	avatarUrl: String?,
	avatarThumb: String? = null,
	isSavedMessages: Boolean,
	onBackClick: () -> Unit,
	onHeaderClick: (() -> Unit)? = null,
	onTrailingClick: (() -> Unit)? = null,
	avatarPainter: Painter? = null,
	dividerColor: Color? = null,
	modifier: Modifier = Modifier,
) = ChatHeaderBar(
	title = title,
	subtitle = subtitle,
	avatarSource = FlowImageSource.of(avatarUrl, avatarThumb),
	isSavedMessages = isSavedMessages,
	onBackClick = onBackClick,
	onHeaderClick = onHeaderClick,
	onTrailingClick = onTrailingClick,
	avatarPainter = avatarPainter,
	dividerColor = dividerColor,
	modifier = modifier,
)
