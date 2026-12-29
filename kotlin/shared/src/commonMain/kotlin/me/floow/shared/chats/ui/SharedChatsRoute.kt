package me.floow.shared.chats.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.uilogic.ChatsListStateHolder

@Composable
fun SharedChatsRoute(
	stateHolder: ChatsListStateHolder,
	onSearchClick: () -> Unit,
	onChatClick: (ChatListItemModel) -> Unit,
	modifier: Modifier = Modifier,
	playbackBar: @Composable () -> Unit = {},
	floatingVideo: @Composable () -> Unit = {},
) {
	val state by stateHolder.state.collectAsState()

	val errors = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(stateHolder) {
        stateHolder.deleteFailures.collect { errors.showSnackbar("Не удалось удалить чатов: $it") }
    }
    SharedChatsScreen(
        snackbarHost = { androidx.compose.material3.SnackbarHost(errors) },
		onSearchClick = onSearchClick,
		state = state,
		onChatClick = onChatClick,
		onChatLongClick = stateHolder::toggleConversationPinned,
		onDeleteConversation = stateHolder::deleteConversations,
		onLoadMore = stateHolder::loadMore,
		onVisiblePeerIdsChanged = stateHolder::setVisiblePresencePeerIds,
		modifier = modifier,
		playbackBar = playbackBar,
		floatingVideo = floatingVideo,
	)
}
