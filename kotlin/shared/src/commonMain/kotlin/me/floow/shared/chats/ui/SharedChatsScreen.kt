package me.floow.shared.chats.ui

import me.floow.uikit.components.media.FlowImageSource
import me.floow.uikit.chat.common.SelectionTopBar
import androidx.compose.runtime.LaunchedEffect
import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import me.floow.uikit.chat.common.chatActionIcon
import me.floow.uikit.chat.model.ChatContextMenuAction
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.blank_girl
import flow.shared.generated.resources.but_it_will_be_soon_we_promise
import flow.shared.generated.resources.chat_muted_icon
import flow.shared.generated.resources.chats_error_generic
import flow.shared.generated.resources.chats_outgoing_prefix
import flow.shared.generated.resources.chats_title
import flow.shared.generated.resources.replyplz
import flow.shared.generated.resources.search_icon
import flow.shared.generated.resources.there_is_nothing
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.uilogic.ChatsScreenState
import me.floow.shared.preview.PreviewFixtures
import me.floow.uikit.components.loading.FlowLoadingIndicator
import me.floow.uikit.components.buttons.SolidOvalIconButton
import me.floow.uikit.components.topbar.TitleTopBarWithActionButton
import me.floow.uikit.theme.LocalTypography
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedChatsScreen(
	onSearchClick: () -> Unit,
	state: ChatsScreenState,
	onChatClick: (ChatListItemModel) -> Unit,
	onChatLongClick: (ChatListItemModel) -> Unit = {},
	onDeleteConversation: (List<ChatListItemModel>, Boolean) -> Unit = { _, _ -> },
	onLoadMore: () -> Unit = {},
	onVisiblePeerIdsChanged: (List<String>) -> Unit = {},
	modifier: Modifier = Modifier,
	playbackBar: @Composable () -> Unit = {},
	floatingVideo: @Composable () -> Unit = {},
	destinationHeader: (@Composable () -> Unit)? = null,
	snackbarHost: @Composable () -> Unit = {},
) {
	val outgoingPrefix = stringResource(Res.string.chats_outgoing_prefix)
	var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
	var pinMenuOpen by remember { mutableStateOf(false) }
	var deleteTargets by remember { mutableStateOf<List<ChatListItemModel>>(emptyList()) }
	val selectableChats = (state as? ChatsScreenState.HasData)?.chats.orEmpty()
		.filter { it.canSelectConversation() }
	val selectedChats = selectableChats.filter { it.id in selectedIds }
	val selectionMode = selectedChats.isNotEmpty()
	val selectedChat = selectedChats.singleOrNull()
	fun closeSelection() {
		selectedIds = emptySet()
		pinMenuOpen = false
	}
	fun toggleSelection(chat: ChatListItemModel) {
		if (!chat.canSelectConversation()) return
		selectedIds = if (chat.id in selectedIds) selectedIds - chat.id else selectedIds + chat.id
		pinMenuOpen = false
	}
	LaunchedEffect(state, selectedIds) {
		if (state is ChatsScreenState.HasData || state is ChatsScreenState.NoChats) {
			val visibleIds = selectableChats.mapTo(hashSetOf()) { it.id }
			selectedIds = selectedIds.intersect(visibleIds)
		}
	}
	PlatformBackHandler(enabled = selectionMode && deleteTargets.isEmpty() && !pinMenuOpen) {
		closeSelection()
	}
	deleteTargets.firstOrNull()?.let { target ->
		DeleteConversationDialog(
			conversationId = target.conversationId ?: return@let,
			count = deleteTargets.size,
			title = target.title,
			avatarSource = FlowImageSource.of(target.avatarUrl, target.avatarThumb),
			onDismiss = { deleteTargets = emptyList() },
			onConfirm = { both ->
				val targets = deleteTargets
				deleteTargets = emptyList()
				closeSelection()
				onDeleteConversation(targets, both)
			},
		)
	}
	Scaffold(
		snackbarHost = snackbarHost,
		containerColor = Color.Transparent,
		topBar = destinationHeader ?: {
			if (selectionMode) {
				SelectionTopBar(
					countLabel = selectedChats.size.toString(),
					onCloseClick = ::closeSelection,
					modifier = Modifier.semantics { contentDescription = "Выбрано чатов: " + selectedChats.size },
				) {
					SolidOvalIconButton(onClick = { deleteTargets = selectedChats }) {
						Icon(
							painterResource(chatActionIcon(ChatContextMenuAction.Delete)),
							if (selectedChat != null) "Удалить чат" else "Удалить выбранные чаты",
							modifier = Modifier.size(FlowIconSize.TopBar),
						)
					}
					if (selectedChat != null) Box {
						SolidOvalIconButton(onClick = { pinMenuOpen = true }) {
							Icon(me.floow.assetboard.shared.AssetIconsFilledMoreVert, "Действия с чатом", modifier = Modifier.size(FlowIconSize.TopBar))
						}
						ChatActionsPopup(expanded = pinMenuOpen, onDismiss = { pinMenuOpen = false }) {
								ChatActionItem(
									label = if (selectedChat.isPinned) "Открепить чат" else "Закрепить чат",
									image = androidx.compose.ui.graphics.vector.rememberVectorPainter(me.floow.assetboard.shared.AssetIconsFilledPushPin),
								) {
									closeSelection()
									onChatLongClick(selectedChat)
								}
						}
					}
				}
			} else TitleTopBarWithActionButton(
				titleText = stringResource(Res.string.chats_title),
				titleTextStyle = LocalTypography.current.titleMedium.copy(
					fontSize = 18.sp,
					fontWeight = FontWeight.Medium,
				),
				actionButton = {
					SolidOvalIconButton(onClick = onSearchClick) {
						Icon(
							painter = painterResource(Res.drawable.search_icon),
							modifier = Modifier
								.size(FlowIconSize.TopBar)
								.padding(FlowIconSize.TopBarAddInset),
							contentDescription = null,
						)
					}
				},
			)
		},
		contentWindowInsets = WindowInsets(0.dp),
		modifier = modifier,
	) { innerPadding ->
		Box(Modifier.fillMaxSize().padding(innerPadding)) {
			val commonModifier = Modifier.fillMaxSize()

			when (state) {
				is ChatsScreenState.Loading -> {
					Box(commonModifier, Alignment.Center) { FlowLoadingIndicator() }
				}

				is ChatsScreenState.Error -> {
					Box(commonModifier, Alignment.Center) {
						Text(text = stringResource(Res.string.chats_error_generic))
					}
				}

				is ChatsScreenState.NoChats -> {
					SharedBlankContentBox(commonModifier)
				}

				is ChatsScreenState.HasData -> {
					ChatsListContent(
						items = state.chats,
						outgoingPrefix = outgoingPrefix,
						repliesInboxAvatar = painterResource(Res.drawable.replyplz),
						mutedIcon = painterResource(Res.drawable.chat_muted_icon),
						onChatClick = { chat -> if (selectionMode) toggleSelection(chat) else onChatClick(chat) },
						onChatLongClick = ::toggleSelection,
						enableLongPress = destinationHeader == null,
						selectedConversationIds = selectedIds,
						isConversationSelectionMode = selectionMode,
						onLoadMore = onLoadMore,
							onVisiblePeerIdsChanged = onVisiblePeerIdsChanged,
						isLoadingMore = state.isLoadingMore,
						showPagingIndicator = destinationHeader == null,
						hasMore = state.hasMore,
						loadMoreError = state.loadMoreError,
						modifier = commonModifier,
					)
				}
			}
			playbackBar()
			floatingVideo()
		}
	}
}

@Composable
private fun SharedBlankContentBox(
	modifier: Modifier = Modifier,
) {
	Box(
		contentAlignment = Alignment.Center,
		modifier = modifier,
	) {
		Column(horizontalAlignment = Alignment.CenterHorizontally) {
			Image(
				painter = painterResource(Res.drawable.blank_girl),
				contentDescription = null,
			)
			Spacer(Modifier.height(24.dp))
			Text(
				text = stringResource(Res.string.there_is_nothing),
				style = LocalTypography.current.titleLarge.copy(fontSize = 24.sp),
			)
			Spacer(Modifier.height(10.dp))
			Text(
				text = stringResource(Res.string.but_it_will_be_soon_we_promise),
				style = LocalTypography.current.bodyMedium,
			)
		}
	}
}

@Composable
fun SharedChatsContent(
	state: ChatsScreenState,
	onSearchClick: () -> Unit = {},
	onChatClick: (ChatListItemModel) -> Unit = {},
	onChatLongClick: (ChatListItemModel) -> Unit = {},
	onDeleteConversation: (List<ChatListItemModel>, Boolean) -> Unit = { _, _ -> },
	onLoadMore: () -> Unit = {},
	onVisiblePeerIdsChanged: (List<String>) -> Unit = {},
	modifier: Modifier = Modifier,
	playbackBar: @Composable () -> Unit = {},
	floatingVideo: @Composable () -> Unit = {},
) {
	SharedChatsScreen(
		onSearchClick = onSearchClick,
		state = state,
		onChatClick = onChatClick,
		onChatLongClick = onChatLongClick,
		onDeleteConversation = onDeleteConversation,
		onLoadMore = onLoadMore,
		onVisiblePeerIdsChanged = onVisiblePeerIdsChanged,
		modifier = modifier,
		playbackBar = playbackBar,
		floatingVideo = floatingVideo,
	)
}

@Preview
@Composable
private fun SharedChatsContentPreview() {
	FlowPreview(darkTheme = false) {
		SharedChatsContent(
			state = PreviewFixtures.mockChatsStateHasData
		)
	}
}

@Preview
@Composable
private fun SharedChatsContentDarkPreview() {
	FlowPreview(darkTheme = true) {
		SharedChatsContent(
			state = PreviewFixtures.mockChatsStateHasData
		)
	}
}

@Preview
@Composable
private fun SharedChatsContentEmptyPreview() {
	FlowPreview(darkTheme = false) {
		SharedChatsContent(
			state = PreviewFixtures.mockChatsStateNoChats
		)
	}
}

@Preview
@Composable
private fun SharedChatsContentLoadingPreview() {
	FlowPreview(darkTheme = false) {
		SharedChatsContent(
			state = PreviewFixtures.mockChatsStateLoading
		)
	}
}

@Preview
@Composable
private fun SharedChatsContentErrorDarkPreview() {
	FlowPreview(darkTheme = true) {
		SharedChatsContent(
			state = PreviewFixtures.mockChatsStateError
		)
	}
}

internal fun ChatListItemModel.canSelectConversation(): Boolean =
	visualType == ChatListItemVisualType.Regular && (conversationId ?: 0L) > 0L
