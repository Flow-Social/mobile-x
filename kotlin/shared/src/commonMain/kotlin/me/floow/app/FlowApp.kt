package me.floow.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import me.floow.app.navigation.FlowRootNavHost
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.cache.DirectChatsLocalStore
import me.floow.domain.data.repos.ChatsRepository
import me.floow.domain.data.repos.PresenceRepository
import me.floow.domain.utils.Logger
import me.floow.shared.auth.AccountLogout
import me.floow.shared.chats.data.runForegroundTextOutbox
import me.floow.uikit.theme.FlowTheme
import me.floow.shared.profile.ui.settings.AppThemeMode
import me.floow.shared.profile.ui.settings.CommonThemePreference
import me.floow.shared.chats.uilogic.direct.ChatThreadRepository
import org.koin.compose.koinInject

@Composable
fun FlowApp(
    darkTheme: Boolean = isSystemInDarkTheme(),
    modifier: Modifier = Modifier,
) {
    val selectedTheme by CommonThemePreference.mode.collectAsState()
    val effectiveDarkTheme = when (selectedTheme) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    koinInject<ChatThreadRepository>() // Start pending direct-chat receipts on app start.
    koinInject<PresenceRepository>()
    koinInject<me.floow.shared.media.outbox.MediaOutboxEngine>() // Restore staged media even without opening a thread.
    val logout = koinInject<AccountLogout>()
    LaunchedEffect(logout) { logout.resumePendingCleanup() }
    val auth = koinInject<AuthenticationManager>()
    val chats = koinInject<ChatsRepository>()
    val directChats = koinInject<DirectChatsLocalStore>()
    val logger = koinInject<Logger>()
    LaunchedEffect(auth, chats, directChats, logger) {
        runForegroundTextOutbox(auth, chats, directChats, logger)
    }
    FlowTheme(darkTheme = effectiveDarkTheme) {
        val navController = rememberNavController()
        Surface(
            modifier = modifier.fillMaxSize()
        ) {
            FlowRootNavHost(navController = navController)
        }
    }
}
