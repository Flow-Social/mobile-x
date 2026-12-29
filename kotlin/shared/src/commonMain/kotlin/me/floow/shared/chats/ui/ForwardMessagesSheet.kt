package me.floow.shared.chats.ui

import flow.shared.generated.resources.share_icon
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import flow.shared.generated.resources.Res
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.UsersRepository
import me.floow.domain.models.ChatForwardResult
import me.floow.domain.models.ChatForwardUnit
import me.floow.shared.chats.uilogic.ChatsScreenState
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.uilogic.ChatsListRepository
import me.floow.uikit.theme.FlowIconSize
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import kotlin.random.Random

data class ChatForwardDraft(
	val units: List<ChatForwardUnit>,
	val from: String?,
	val preview: String?,
	val thumbnail: String?,
	val comments: Boolean = false,
	val requestKey: String = "draft-" + Random.nextLong() + "-" + Random.nextLong(),
) {
	val hasAlbum: Boolean get() = units.any(ChatForwardUnit::requiresAlbumForwarding)
}

internal fun prepareChatForward(
	messages: Collection<ChatMessageItemModel>,
	wholeAlbumIds: Set<String> = emptySet(),
): ChatForwardDraft? {
	val ordered = messages.filter { it.id > 0L && !it.isDeleted }.distinctBy { it.id }.sortedBy { it.id }
	if (ordered.isEmpty()) return null
	fun group(message: ChatMessageItemModel) =
		(message.content as? ChatMessageContent.Image)?.groupId?.takeIf(String::isNotBlank)
	val groups = ordered.filter { group(it) != null }.groupBy(::group)
	val consumed = mutableSetOf<String>()
	val units = ordered.mapNotNull { message ->
		val groupId = group(message)
		if (groupId == null) return@mapNotNull ChatForwardUnit(listOf(message.id))
		if (!consumed.add(groupId)) return@mapNotNull null
		if (groupId in wholeAlbumIds) {
			// The server resolves all visible members from this single anchor,
			// including photos outside the currently loaded chat window.
			ChatForwardUnit(listOf(message.id), wholeAlbum = true)
		} else {
			val photoIds = groups[groupId].orEmpty()
				.sortedWith(compareBy({ (it.content as ChatMessageContent.Image).position }, { it.id }))
				.map { it.id }
			ChatForwardUnit(photoIds)
		}
	}
	val authors = ordered.mapNotNull { it.forwardedFrom ?: it.senderDisplayName }
		.filter(String::isNotBlank).distinct()
	val photo = ordered.firstNotNullOfOrNull { it.content as? ChatMessageContent.Image }
	val caption = ordered.firstNotNullOfOrNull { it.text.takeIf(String::isNotBlank) }
	return ChatForwardDraft(
		units = units,
		from = authors.takeIf { it.isNotEmpty() }?.take(2)?.joinToString(", ")
			?: if (ordered.all { it.isOutgoing }) "Вы" else null,
		preview = caption,
		thumbnail = photo?.thumbnailUrl?.takeIf(String::isNotBlank) ?: photo?.remoteUrl ?: photo?.localPath,
	)
}

internal fun prepareCommentForward(ids: List<Long>): ChatForwardDraft? = ids
	.filter { it > 0L }.distinct().takeIf { it.isNotEmpty() }
	?.let { ChatForwardDraft(it.map { id -> ChatForwardUnit(listOf(id)) }, null, "Комментарий", null, comments = true) }

internal suspend fun sendChatForward(chats: ChatsRepository, conversationId: Long, draft: ChatForwardDraft): ChatForwardResult =
	dispatchChatForward(
		conversationId = conversationId,
		draft = draft,
		forwardBatch = chats::forwardBatch,
		forwardSingle = { chat, id, isComment, key -> chats.forwardMessage(chat, id, isComment, false, key) },
	)

internal suspend fun dispatchChatForward(
	conversationId: Long,
	draft: ChatForwardDraft,
	forwardBatch: suspend (Long, List<ChatForwardUnit>, String) -> ChatForwardResult,
	forwardSingle: suspend (Long, Long, Boolean, String) -> Boolean,
): ChatForwardResult {
	if (conversationId <= 0L || draft.units.isEmpty() || draft.units.sumOf { it.messageIds.size } > 100) {
		return ChatForwardResult.Failed
	}
	if (draft.hasAlbum) {
		// No legacy fallback: a mixed selection must not start sending when its
		// album-preserving endpoint is not available on this server.
		return forwardBatch(conversationId, draft.units, draft.requestKey)
	}
	for ((index, unit) in draft.units.withIndex()) {
		val id = unit.messageIds.singleOrNull() ?: return ChatForwardResult.Failed
		if (!forwardSingle(conversationId, id, draft.comments, draft.requestKey + ":" + index)) {
			return ChatForwardResult.Failed
		}
	}
	return ChatForwardResult.Sent
}

@Composable
internal fun ForwardDestinationScreen(
	onBack: () -> Unit,
	onChoose: (ChatListItemModel, Long) -> Unit,
) {
	val chats = koinInject<ChatsRepository>()
	val users = koinInject<UsersRepository>()
	val list = koinInject<ChatsListRepository>()
	val recent by list.observeChats().collectAsState()
	val paging by list.observePagingState().collectAsState()
	val scope = rememberCoroutineScope()
	var query by remember { mutableStateOf("") }
	var results by remember { mutableStateOf<List<ChatListItemModel>>(emptyList()) }
	var loading by remember { mutableStateOf(false) }
	var opening by remember { mutableStateOf(false) }
	var error by remember { mutableStateOf<String?>(null) }
	val saved = remember {
		ChatListItemModel(
			id = "forward:saved", title = "Избранное", previewText = "", timeLabel = "", unreadCount = 0,
			isMuted = false, isOnline = false, avatarUrl = null, isOutgoingPreview = false,
			deliveryStatus = null, visualType = ChatListItemVisualType.SavedMessages,
		)
	}
	LaunchedEffect(list) { if (recent.isNullOrEmpty()) list.refreshChats() }
	LaunchedEffect(query) {
		val term = query.trim()
		results = emptyList()
		error = null
		loading = term.isNotEmpty()
		if (term.isEmpty()) return@LaunchedEffect
		delay(300)
		val response = try {
			users.searchUsers(term)
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			error = "Не удалось найти пользователей"
			loading = false
			return@LaunchedEffect
		}
		when (response) {
			is GetDataResponse.Success -> results = response.data.map { user ->
				ChatListItemModel(
					id = "forward:user:" + user.id, peerUserId = user.id,
					title = user.name?.value ?: user.username?.value ?: "Пользователь",
					previewText = user.username?.value.orEmpty(), timeLabel = "", unreadCount = 0,
					isMuted = false, isOnline = false, avatarUrl = user.avatarUrl, avatarThumb = user.avatarThumb,
					isOutgoingPreview = false, deliveryStatus = null, visualType = ChatListItemVisualType.Regular,
				)
			}
			is GetDataResponse.Error -> error = "Не удалось найти пользователей"
		}
		loading = false
	}
	val term = query.trim()
	val candidates = remember(recent, results, term) {
		val recents = recent.orEmpty().filter { it.visualType == ChatListItemVisualType.Regular }
		val favorite = recent.orEmpty().firstOrNull { it.visualType == ChatListItemVisualType.SavedMessages } ?: saved
		val localMatches = (listOf(favorite) + recents).filter { it.title.contains(term, ignoreCase = true) }
		val knownPeers = recents.mapNotNull { row -> row.peerUserId?.let { it to row } }.toMap()
		(localMatches + results.map { person -> knownPeers[person.peerUserId] ?: person })
			.distinctBy { it.peerUserId ?: it.id }
	}
	fun choose(person: ChatListItemModel) {
		if (opening) return
		person.conversationId?.takeIf { it > 0L }?.let { return onChoose(person, it) }
		opening = true
		error = null
		scope.launch {
			try {
				val response = if (person.visualType == ChatListItemVisualType.SavedMessages) {
					chats.getOrCreateSavedMessagesConversation()
				} else {
					chats.getOrCreateDirectConversation(person.peerUserId ?: return@launch)
				}
				val id = (response as? GetDataResponse.Success)?.data?.id
				if (id != null && id > 0L) onChoose(person, id) else error = "Не удалось открыть чат. Попробуйте ещё раз."
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				error = "Не удалось открыть чат. Попробуйте ещё раз."
			} finally {
				opening = false
			}
		}
	}
	Column(
		Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
			.statusBarsPadding().navigationBarsPadding().imePadding().testTag("forward_destinations"),
	) {
		SharedChatsScreen(
			onSearchClick = {},
			state = ChatsScreenState.HasData(
				chats = candidates,
				hasMore = term.isEmpty() && paging.hasMore,
				isLoadingMore = term.isEmpty() && paging.isLoadingMore,
				loadMoreError = term.isEmpty() && paging.loadMoreError,
			),
			onChatClick = ::choose,
			onLoadMore = { scope.launch { list.loadMoreChats() } },
			destinationHeader = {
				Column {
					me.floow.uikit.components.topbar.SearchTopBar(
						onBackClick = onBack,
						placeholder = "Переслать…",
						searchFieldValue = query,
						onSearchFieldUpdate = { query = it.take(120) },
					)
					error?.let { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
					if (candidates.isEmpty() && !loading && error == null) {
						Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
							Text("Ничего не найдено", style = MaterialTheme.typography.bodyMedium)
						}
					}
				}
			},
		)
	}
}

@Composable
internal fun ForwardDraftPreview(
	draft: ChatForwardDraft,
	error: String?,
	onCancel: () -> Unit,
) {
	val title = when {
		draft.units.size == 1 && draft.hasAlbum -> "Переслать фотоальбом"
		draft.units.size == 1 -> "Переслать сообщение"
		else -> "Переслать · " + draft.units.size
	}
	val subtitle = listOfNotNull(draft.from?.let { "От $it" }, draft.preview).joinToString(" · ")
	Column(Modifier.fillMaxWidth().testTag("forward_draft")) {
		Row(
			Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			val thumb = draft.thumbnail
			if (thumb == null) {
				Icon(painterResource(Res.drawable.share_icon), null, tint = MaterialTheme.colorScheme.primary)
			} else {
				AsyncImage(
					model = thumb,
					contentDescription = null,
					contentScale = ContentScale.Crop,
					modifier = Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)),
				)
			}
			Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
				Text(title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
				if (subtitle.isNotEmpty()) Text(
					subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
					color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
				)
			}
			IconButton(onClick = onCancel) {
				Icon(me.floow.assetboard.shared.AssetIconsFilledClose, "Отменить пересылку", modifier = Modifier.size(FlowIconSize.Default))
			}
		}
		error?.let { Text(it, Modifier.padding(horizontal = 14.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
	}
}
