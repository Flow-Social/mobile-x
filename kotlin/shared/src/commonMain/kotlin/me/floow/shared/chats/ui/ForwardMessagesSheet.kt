package me.floow.shared.chats.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.UsersRepository
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.uilogic.ChatsListRepository
import me.floow.uikit.components.avatar.NetworkAvatar
import me.floow.uikit.components.media.FlowImageSource
import me.floow.uikit.components.sheet.FlowModalSheetOverlay
import org.koin.compose.koinInject
import kotlin.random.Random

private data class Recipient(val key: String, val title: String, val avatar: String?, val thumb: String?, val conversation: Long? = null)

@Composable
internal fun ForwardMessagesSheet(ids: List<Long>, comments: Boolean, onClose: () -> Unit, onSent: () -> Unit) {
    val chats = koinInject<ChatsRepository>()
    val users = koinInject<UsersRepository>()
    val list = koinInject<ChatsListRepository>()
    val recent by list.observeChats().collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Recipient>()) }
    var loading by remember { mutableStateOf(false) }
    var searchFailed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptyMap<String, Recipient>()) }
    var hide by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val delivered = remember { mutableSetOf<Pair<Long, Long>>() }
    val keys = remember { mutableMapOf<Pair<Long, Long>, String>() }
    val destinations = remember { mutableMapOf<String, Long>() }
    LaunchedEffect(list) { if (recent.isNullOrEmpty()) list.refreshChats() }
    LaunchedEffect(query) {
        val term = query.trim()
        results = emptyList()
        searchFailed = false
        loading = term.isNotEmpty()
        if (!loading) return@LaunchedEffect
        delay(300)
        when (val response = users.searchUsers(term)) {
            is GetDataResponse.Success -> results = response.data.map { user ->
                Recipient(user.id, user.name?.value ?: user.username?.value ?: "Пользователь", user.avatarUrl, user.avatarThumb)
            }
            is GetDataResponse.Error -> searchFailed = true
        }
        loading = false
    }
    val recipients = remember(recent, results, query) {
        val existing = recent.orEmpty().filter { it.visualType == ChatListItemVisualType.Regular }.mapNotNull {
            Recipient(it.peerUserId ?: return@mapNotNull null, it.title, it.avatarUrl, it.avatarThumb, it.conversationId)
        }
        val saved = Recipient("saved", "Избранное", null, null)
        ((listOf(saved) + existing).filter { it.title.contains(query.trim(), true) } + results).distinctBy { it.key }
    }
    fun send() {
        if (sending || selected.isEmpty()) return
        sending = true
        error = null
        scope.launch {
            try {
                for (recipient in selected.values) {
                    val conversation = destinations.getOrPut(recipient.key) {
                        recipient.conversation?.takeIf { it > 0 } ?: run {
                            val result = if (recipient.key == "saved") chats.getOrCreateSavedMessagesConversation()
                                else chats.getOrCreateDirectConversation(recipient.key)
                            (result as? GetDataResponse.Success)?.data?.id ?: error("recipient")
                        }
                    }
                    for (source in ids) {
                        val pair = conversation to source
                        if (pair in delivered) continue
                        val key = keys.getOrPut(pair) { "forward-${Random.nextLong()}-${Random.nextLong()}" }
                        if (!chats.forwardMessage(conversation, source, comments, hide, key)) error("forward")
                        delivered += pair
                    }
                }
                onSent()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Отправлено ${delivered.size} из ${selected.size * ids.size}. Повторить оставшиеся?"
            } finally {
                sending = false
            }
        }
    }
    FlowModalSheetOverlay(entryId = ids.first(), onClose = onClose, canDragToDismiss = !sending,
        shouldClose = { !sending }, avoidIme = true, sheetHeightFraction = .8f,
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text("Переслать · ${ids.size}", style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.fillMaxWidth().then(dragHandleModifier).padding(vertical = 16.dp))
            OutlinedTextField(query, { query = it }, placeholder = { Text("Имя или никнейм") },
                singleLine = true, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth())
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f)) {
                if (searchFailed) item { Text("Не удалось найти пользователей", color = MaterialTheme.colorScheme.error) }
                if (!loading && !searchFailed && recipients.isEmpty()) item { Text("Никого не нашли", Modifier.padding(16.dp)) }
                items(recipients, key = { it.key }) { person ->
                    val checked = person.key in selected
                    Row(Modifier.fillMaxWidth().clickable(enabled = !sending && error == null) {
                        selected = if (checked) selected - person.key else selected + (person.key to person)
                    }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        NetworkAvatar(person.title, FlowImageSource.of(person.avatar, person.thumb), size = 42.dp)
                        Text(person.title, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Checkbox(checked, onCheckedChange = null)
                    }
                }
                if (query.isBlank() && list.observePagingState().value.hasMore) item {
                    TextButton(onClick = { scope.launch { list.loadMoreChats() } }) { Text("Ещё чаты") }
                }
            }
            Row(Modifier.fillMaxWidth().clickable(enabled = !sending && error == null) { hide = !hide }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(hide, onCheckedChange = null)
                Text("Скрыть имя автора", Modifier.padding(start = 12.dp))
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, enabled = !sending) { Text("Отмена") }
                Button(onClick = ::send, enabled = !sending && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp), shape = RoundedCornerShape(14.dp)) {
                    Text(if (sending) "Отправляем…" else if (error != null) "Повторить" else "Переслать · ${selected.size}")
                }
            }
        }
    }
}
