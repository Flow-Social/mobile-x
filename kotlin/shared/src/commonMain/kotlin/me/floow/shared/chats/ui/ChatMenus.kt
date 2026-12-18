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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.models.DirectChatMessage
import me.floow.uikit.components.sheet.FlowModalSheetOverlay
import org.koin.compose.koinInject
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*

@Composable
internal fun ChatActionMenu(
    id: Long, title: String, onClose: () -> Unit,
    profile: (() -> Unit)? = null, search: (() -> Unit)? = null,
    download: (() -> Unit)? = null, forward: (() -> Unit)? = null, delete: (() -> Unit)? = null,
) {
    FlowModalSheetOverlay(entryId = id, onClose = onClose, canDragToDismiss = true,
        sheetHeightFraction = .36f, minSheetHeight = 270.dp, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text(title, Modifier.fillMaxWidth().then(dragHandleModifier).padding(16.dp),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            MenuRow("Профиль", Icons.Outlined.Person, profile)
            MenuRow("Поиск", Icons.Outlined.Search, search)
            MenuRow("Скачать", Icons.Outlined.FileDownload, download)
            MenuRow("Переслать", Icons.Outlined.Forward, forward)
            MenuRow(if (search == null) "Удалить фото" else "Удалить диалог", Icons.Outlined.Delete, delete, true)
        }
    }
}

@Composable
private fun MenuRow(label: String, image: ImageVector, action: (() -> Unit)?, destructive: Boolean = false) {
    if (action == null) return
    val tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().clickable(onClick = action).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(image, null, tint = tint)
        Text(label, Modifier.padding(start = 14.dp), color = tint, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun ChatSearchSheet(id: Long, close: () -> Unit, jump: (Long) -> Unit) {
    val chats = koinInject<ChatsRepository>()
    var query by remember { mutableStateOf("") }
    val term = query.trim()
    var hits by remember(term) { mutableStateOf(emptyList<DirectChatMessage>()) }
    var cursor by remember(term) { mutableStateOf<Long?>(null) }
    var next by remember(term) { mutableStateOf<Long?>(null) }
    var loading by remember(term) { mutableStateOf(false) }
    var failed by remember(term) { mutableStateOf(false) }
    var attempt by remember(term) { mutableIntStateOf(0) }
    LaunchedEffect(term, cursor, attempt) {
        if (term.isEmpty()) return@LaunchedEffect
        loading = true
        failed = false
        if (cursor == null) delay(300)
        val page = chats.searchMessages(id, term, cursor)
        if (page == null) failed = true else {
            hits = (hits + page.items.asReversed()).distinctBy { it.id }
            next = page.nextBeforeId
        }
        loading = false
    }
    FlowModalSheetOverlay(entryId = id, onClose = close, canDragToDismiss = true, avoidIme = true,
        sheetHeightFraction = .78f, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text("Поиск в чате", Modifier.fillMaxWidth().then(dragHandleModifier).padding(vertical = 16.dp),
                style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(query, { query = it.take(256) }, Modifier.fillMaxWidth(),
                placeholder = { Text("Текст сообщения") }, singleLine = true, shape = RoundedCornerShape(16.dp))
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!loading && term.isNotEmpty() && hits.isEmpty() && !failed) Text("Ничего не найдено", Modifier.padding(16.dp))
            LazyColumn {
                items(hits, key = { it.id }) { item ->
                    Column(Modifier.fillMaxWidth().clickable { jump(item.id) }.padding(vertical = 12.dp)) {
                        Text(item.sender.name ?: item.sender.username ?: "Сообщение",
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                        Text(item.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!loading && (failed || next != null)) item {
                    TextButton(onClick = { if (failed) attempt++ else cursor = next }) {
                        Text(if (failed) "Ошибка поиска. Повторить" else "Показать ещё")
                    }
                }
            }
        }
    }
}
