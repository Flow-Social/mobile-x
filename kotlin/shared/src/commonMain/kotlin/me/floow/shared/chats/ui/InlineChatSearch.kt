package me.floow.shared.chats.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.models.DirectChatMessage
import me.floow.domain.models.DirectChatMessagesPage
import org.koin.compose.koinInject

@Stable
internal class InlineChatSearch {
	var query by mutableStateOf("")
		private set
	var showResults by mutableStateOf(false)
	var hits by mutableStateOf<List<DirectChatMessage>>(emptyList())
		private set
	var activeIndex by mutableIntStateOf(-1)
		private set
	var loading by mutableStateOf(false)
		private set
	var failed by mutableStateOf(false)
		private set
	var nextBeforeId by mutableStateOf<Long?>(null)
		private set
	var requestedBeforeId by mutableStateOf<Long?>(null)
		private set
	var requestVersion by mutableIntStateOf(0)
		private set
	private var advanceAfterLoad = false

	val activeMessageId: Long? get() = hits.getOrNull(activeIndex)?.id

	fun updateQuery(text: String) {
		val updated = text.take(256)
		if (query.trim() != updated.trim()) {
			hits = emptyList()
			activeIndex = -1
			requestedBeforeId = null
			nextBeforeId = null
			advanceAfterLoad = false
			failed = false
			loading = updated.isNotBlank()
			requestVersion++
		}
		query = updated
	}

	fun showNewer() {
		if (activeIndex > 0) activeIndex--
	}

	fun showOlder() {
		when {
			activeIndex < hits.lastIndex -> activeIndex++
			nextBeforeId != null -> loadMore(advance = true)
		}
	}

	fun openHit(index: Int) {
		if (index in hits.indices) activeIndex = index
		showResults = false
	}

	fun loadMore(advance: Boolean = false) {
		if (loading || nextBeforeId == null) return
		advanceAfterLoad = advance
		requestedBeforeId = nextBeforeId
		startRequest()
	}

	fun retry() {
		if (!loading && failed) startRequest()
	}

	fun acceptPage(page: DirectChatMessagesPage?) {
		loading = false
		failed = page == null
		if (page == null) return
		val oldSize = hits.size
		// The API provides each page oldest-first, while navigation starts at the newest match.
		hits = (hits + page.items.asReversed()).distinctBy { it.id }
		nextBeforeId = page.nextBeforeId.takeUnless { it == requestedBeforeId }
		when {
			activeIndex < 0 && hits.isNotEmpty() -> activeIndex = 0
			advanceAfterLoad && oldSize < hits.size -> activeIndex = oldSize
		}
		advanceAfterLoad = false
	}

	private fun startRequest() {
		failed = false
		loading = true
		requestVersion++
	}
}

@Composable
internal fun rememberInlineChatSearch(conversationId: Long): InlineChatSearch {
	val state = remember(conversationId) { InlineChatSearch() }
	val repository = koinInject<ChatsRepository>()
	val term = state.query.trim()
	val version = state.requestVersion
	LaunchedEffect(conversationId, term, version) {
		if (term.isEmpty()) return@LaunchedEffect
		val cursor = state.requestedBeforeId
		if (cursor == null) delay(300)
		val page = try {
			repository.searchMessages(conversationId, term, cursor)
		} catch (exception: CancellationException) {
			throw exception
		} catch (_: Exception) {
			null
		}
		if (state.requestVersion == version) state.acceptPage(page)
	}
	return state
}

@Composable
internal fun InlineChatSearchHeader(state: InlineChatSearch, close: () -> Unit) {
	me.floow.uikit.components.topbar.SearchTopBar(
		onBackClick = close,
		placeholder = "Поиск в чате",
		searchFieldValue = state.query,
		onSearchFieldUpdate = state::updateQuery,
		autoFocusOnStart = true,
		modifier = Modifier.testTag("chat_inline_search_field"),
	)
}

@Composable
internal fun InlineChatSearchBar(state: InlineChatSearch) {
	val keyboard = LocalSoftwareKeyboardController.current
	Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
		HorizontalDivider()
		Row(
			modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			val position = state.activeIndex + 1
			val count = state.hits.size
			val label = when {
				state.loading && count == 0 -> "Ищем…"
				state.failed && count == 0 -> "Ошибка поиска"
				count == 0 && state.query.isBlank() -> "Введите запрос"
				count == 0 -> "Ничего не найдено"
				state.nextBeforeId != null -> "$position из $count+"
				else -> "$position из $count"
			}
			Text(
				label,
				modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			if (state.showResults || (count > 0 && !state.failed)) {
				TextButton(onClick = {
					state.showResults = !state.showResults
					if (state.showResults) keyboard?.hide()
				}) { Text(if (state.showResults) "В чате" else "Списком") }
			} else if (state.failed) {
				TextButton(onClick = state::retry) { Text("Повторить") }
			}
			IconButton(
				onClick = { state.showOlder() },
				enabled = !state.showResults && (state.activeIndex in 0 until state.hits.lastIndex ||
					(state.nextBeforeId != null && !state.loading && !state.failed)),
			) {
				Icon(me.floow.assetboard.coreuikit.AssetIconsFilledKeyboardArrowUp, "Предыдущее совпадение")
			}
			IconButton(onClick = state::showNewer, enabled = !state.showResults && state.activeIndex > 0) {
				Icon(me.floow.assetboard.coreuikit.AssetIconsFilledKeyboardArrowDown, "Следующее совпадение")
			}
		}
	}
}

@Composable
internal fun InlineChatSearchResults(state: InlineChatSearch) {
	LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
		itemsIndexed(state.hits, key = { _, item -> item.id }) { index, message ->
			Column(
				modifier = Modifier.fillMaxWidth()
					.then(if (index == state.activeIndex) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
					.clickable { state.openHit(index) }.padding(horizontal = 16.dp, vertical = 10.dp),
				verticalArrangement = Arrangement.spacedBy(2.dp),
			) {
				Text(message.sender.name ?: message.sender.username ?: "Сообщение", style = MaterialTheme.typography.labelLarge)
				Text(
					message.text.ifBlank { "Вложение" },
					style = MaterialTheme.typography.bodyMedium,
					maxLines = 3,
					overflow = TextOverflow.Ellipsis,
				)
			}
			HorizontalDivider()
		}
		if (state.failed) {
			item {
				Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
					TextButton(onClick = state::retry) { Text("Повторить поиск") }
				}
			}
		} else if (!state.loading && state.nextBeforeId != null) {
			item {
				Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
					TextButton(onClick = { state.loadMore() }) { Text("Показать ещё") }
				}
			}
		}
	}
}

