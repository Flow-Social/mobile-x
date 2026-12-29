package me.floow.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import me.floow.app.navigation.FlowRootNavHost
import me.floow.domain.data.repos.PresenceRepository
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
    FlowTheme(darkTheme = effectiveDarkTheme) {
        val navController = rememberNavController()
        Surface(
            modifier = modifier.fillMaxSize()
        ) {
            FlowRootNavHost(navController = navController)
        }
    }
}
