package me.floow.shared.chats.ui

import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.PushPin
import me.floow.uikit.components.loading.FlowInlineLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import coil3.compose.AsyncImage
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.floow.shared.chats.model.ChatDeliveryStatus
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.model.ConversationActivityState
import me.floow.uikit.chat.components.MessageDeliveryStatusIcon
import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
import me.floow.uikit.components.avatar.NetworkAvatar
import me.floow.uikit.theme.LocalTypography

@Composable
fun ChatsListContent(
	items: List<ChatListItemModel>,
	outgoingPrefix: String,
	repliesInboxAvatar: Painter,
	mutedIcon: Painter,
	onChatClick: (ChatListItemModel) -> Unit,
	onChatLongClick: (ChatListItemModel) -> Unit = {},
	onLoadMore: () -> Unit = {},
	isLoadingMore: Boolean = false,
	hasMore: Boolean = false,
	loadMoreError: Boolean = false,
	onVisiblePeerIdsChanged: (List<String>) -> Unit = {},
	modifier: Modifier = Modifier,
	selectedConversationIds: Set<String> = emptySet(),
	isConversationSelectionMode: Boolean = false,
	enableLongPress: Boolean = true,
	showPagingIndicator: Boolean = true,
) {
	val listState = rememberLazyListState()
	LaunchedEffect(listState, items) {
		snapshotFlow {
			listState.layoutInfo.visibleItemsInfo.mapNotNull { info -> info.key as? String }
				.toSet()
				.let { visibleKeys ->
					items.asSequence()
						.filter { it.id in visibleKeys }
						.mapNotNull { it.peerUserId?.trim()?.takeIf(String::isNotEmpty) }
						.distinct()
						.toList()
				}
		}.distinctUntilChanged().collect(onVisiblePeerIdsChanged)
	}
	LazyColumn(
		modifier = modifier,
		state = listState,
	) {
		item { Spacer(Modifier.height(8.dp)) }
		items(
			items = items,
			key = ChatListItemModel::id,
		) { chat ->
			ChatListItem(
				chat = chat,
				outgoingPrefix = outgoingPrefix,
				repliesInboxAvatar = repliesInboxAvatar,
				mutedIcon = mutedIcon,
				onClick = onChatClick,
				onLongClick = onChatLongClick.takeIf { enableLongPress && chat.canSelectConversation() },
				selected = chat.id in selectedConversationIds,
				inSelectionMode = isConversationSelectionMode,
				modifier = Modifier
					.fillMaxWidth()
					.animateItem(),
			)
		}
		if (hasMore || isLoadingMore || loadMoreError) {
			item(key = "chats_load_more") {
				LaunchedEffect(hasMore, isLoadingMore, loadMoreError, items.size) {
					if (hasMore && !isLoadingMore && !loadMoreError) {
						onLoadMore()
					}
				}
				Box(
					modifier = Modifier
						.fillMaxWidth()
						.padding(vertical = 16.dp),
					contentAlignment = Alignment.Center,
				) {
					when {
						isLoadingMore && showPagingIndicator -> {
							FlowInlineLoadingIndicator()
						}
						loadMoreError -> {
							TextButton(onClick = onLoadMore) {
								Text("Повторить")
							}
						}
					}
				}
			}
		}
	}
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatListItem(
	chat: ChatListItemModel,
	outgoingPrefix: String,
	repliesInboxAvatar: Painter,
	mutedIcon: Painter,
	onClick: (ChatListItemModel) -> Unit,
	onLongClick: ((ChatListItemModel) -> Unit)?,
	selected: Boolean,
	inSelectionMode: Boolean,
	modifier: Modifier = Modifier,
) {
	val activityPreview = when (val activity = chat.activityState) {
		is ConversationActivityState.Typing -> "печатает..."
		is ConversationActivityState.Sending -> "отправка..."
		is ConversationActivityState.RecordingVideo -> "записывает видео..."
		is ConversationActivityState.Draft -> activity.text
			.takeIf(String::isNotBlank)
			?.let { "Черновик: $it" }
			?: "Черновик"
		ConversationActivityState.None -> null
	}
	val showUnreadBadge = chat.unreadCount > 0
	val deliveryStatus = chat.deliveryStatus.takeIf {
		chat.isOutgoingPreview && !showUnreadBadge && activityPreview == null
	}

	Row(
		modifier = modifier
			.then(if (selected) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)) else Modifier)
			.then(if (inSelectionMode && onLongClick != null) Modifier.semantics { this.selected = selected } else Modifier)
			.combinedClickable(
				enabled = !inSelectionMode || onLongClick != null,
				onClick = { onClick(chat) },
				onLongClickLabel = "Выбрать чат",
				onLongClick = onLongClick?.let { callback -> { callback(chat) } },
			)
			.padding(horizontal = 14.dp, vertical = 8.dp)
			.height(62.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		AvatarBox(
			name = chat.title,
			avatarUrl = chat.avatarUrl,
			avatarThumb = chat.avatarThumb,
			visualType = chat.visualType,
			isOnline = chat.isOnline,
			repliesInboxAvatar = repliesInboxAvatar,
			selected = selected,
		)

		Spacer(Modifier.width(12.dp))

		Column(modifier = Modifier.weight(1f)) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text(
					text = chat.title,
					modifier = Modifier.weight(1f),
					style = LocalTypography.current.titleMedium.copy(
						fontSize = 18.sp,
						fontWeight = FontWeight.Medium,
					),
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)

				if (chat.isMuted) {
					Spacer(Modifier.width(4.dp))
					Icon(
						painter = mutedIcon,
						contentDescription = null,
						tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlowIconSize.Status),
					)
				}

				if (deliveryStatus != null) {
					Spacer(Modifier.width(4.dp))
					MessageDeliveryStatusIcon(
						status = when (deliveryStatus) {
							ChatDeliveryStatus.Sending -> ChatMessageDeliveryStatus.SENDING
							ChatDeliveryStatus.Failed -> ChatMessageDeliveryStatus.FAILED
							ChatDeliveryStatus.Sent, ChatDeliveryStatus.Read -> ChatMessageDeliveryStatus.SENT
						},
						isRead = deliveryStatus == ChatDeliveryStatus.Read,
					)
				}

				if (chat.isPinned) {
					Spacer(Modifier.width(4.dp))
					Icon(
						imageVector = me.floow.assetboard.shared.AssetIconsFilledPushPin,
						contentDescription = null,
						tint = MaterialTheme.colorScheme.primary,
						modifier = Modifier.size(FlowIconSize.Status),
					)
				}

				if (deliveryStatus != null || chat.isPinned) {
					Spacer(Modifier.width(4.dp))
				}

				Text(
					text = chat.timeLabel,
					style = LocalTypography.current.captionMedium.copy(fontWeight = FontWeight.Medium),
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}

			Spacer(Modifier.height(4.dp))

			Row(verticalAlignment = Alignment.CenterVertically) {
				val mediaPreview = chat.mediaPreview
				if (mediaPreview != null && mediaPreview.thumbnailUrl.isNotBlank()) {
					val shape = if (mediaPreview.isCircle) CircleShape else RoundedCornerShape(4.dp)
					AsyncImage(
						model = mediaPreview.thumbnailUrl,
						contentDescription = null,
						contentScale = ContentScale.Crop,
						modifier = Modifier
							.size(18.dp)
							.clip(shape),
					)
					Spacer(Modifier.width(6.dp))
				}

				val rawPreviewText = activityPreview ?: if (chat.isOutgoingPreview) {
					outgoingPrefix + chat.previewText
				} else {
					chat.previewText
				}
				val isDraft = chat.activityState is ConversationActivityState.Draft

				val previewTextColor = MaterialTheme.colorScheme.onSurfaceVariant
				val previewStyle = LocalTypography.current.bodyMedium.copy(fontSize = 16.sp)
				val previewText = if (isDraft) {
					buildAnnotatedString {
						withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) {
							append(DRAFT_PREVIEW_LABEL)
						}
						append(rawPreviewText.removePrefix(DRAFT_PREVIEW_LABEL))
					}
				} else {
					buildAnnotatedString {
						append(rawPreviewText)
					}
				}
				Text(
					text = previewText,
					modifier = Modifier.weight(1f),
					style = previewStyle,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					color = previewTextColor,
				)

				if (showUnreadBadge) {
					Spacer(Modifier.width(8.dp))
					UnreadBadge(chat.unreadCount)
				}
			}
		}
	}
}

private const val DRAFT_PREVIEW_LABEL = "Черновик"

@Composable
private fun UnreadBadge(count: Int, modifier: Modifier = Modifier) {
	val text = if (count > 99) "99+" else count.toString()
	Box(
		modifier = modifier
			.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
			.clip(CircleShape)
			.background(MaterialTheme.colorScheme.primary)
			.padding(horizontal = 10.dp, vertical = 4.dp),
		contentAlignment = Alignment.Center,
	) {
		Text(
			text = text,
			style = LocalTypography.current.labelMedium.copy(fontWeight = FontWeight.Medium),
			color = MaterialTheme.colorScheme.onPrimary,
		)
	}
}

@Composable
private fun AvatarBox(
	name: String,
	avatarUrl: String?,
	avatarThumb: String?,
	visualType: ChatListItemVisualType,
	isOnline: Boolean,
	repliesInboxAvatar: Painter,
	selected: Boolean = false,
) {
	Box {
		when (visualType) {
			ChatListItemVisualType.SavedMessages -> {
				Box(
					modifier = Modifier
						.size(52.dp)
						.clip(CircleShape)
						.background(MaterialTheme.colorScheme.primary),
					contentAlignment = Alignment.Center,
				) {
					Icon(
						imageVector = me.floow.assetboard.shared.AssetIconsFilledBookmark,
						contentDescription = null,
						tint = MaterialTheme.colorScheme.onPrimary,
						modifier = Modifier.size(FlowIconSize.Default),
					)
				}
			}

			ChatListItemVisualType.RepliesInbox -> {
				Image(
					painter = repliesInboxAvatar,
					contentDescription = null,
					modifier = Modifier
						.size(52.dp)
						.clip(CircleShape),
				)
			}

			ChatListItemVisualType.Regular -> {
				NetworkAvatar(
					name = name,
					thumbUrl = avatarThumb,
					targetUrl = avatarUrl,
					size = 52.dp,
					modifier = Modifier,
					shape = CircleShape,
				)
			}
		}

		if (selected) {
			Box(
				modifier = Modifier.align(Alignment.BottomEnd)
                    .offset(x = 1.dp, y = 1.dp)
                    .size(22.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    me.floow.assetboard.shared.AssetIconsFilledCheck,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(FlowIconSize.Selection),
                )
			}
		} else if (isOnline && visualType == ChatListItemVisualType.Regular) {
			Box(
				Modifier
					.clip(CircleShape)
					.background(MaterialTheme.colorScheme.background)
					.padding(3.dp)
					.clip(CircleShape)
					.size(12.dp)
					.background(Color(0xFF5ACD30))
					.align(Alignment.BottomEnd),
			)
		}
	}
}
