package me.floow.shared.profile.ui.settings

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.floow.shared.chats.ui.PlatformBackHandler
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.flow_icon_christmas
import flow.shared.generated.resources.flow_icon_dark
import flow.shared.generated.resources.flow_icon_default
import flow.shared.generated.resources.flow_icon_halloween
import org.jetbrains.compose.resources.painterResource
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
public fun SettingsContent(
    currentTheme: AppThemeMode = AppThemeMode.DARK,
    onThemeChange: (AppThemeMode) -> Unit = {},
    currentIcon: AppIconMode = AppIconMode.DEFAULT,
    onIconChange: (AppIconMode) -> Unit = {},
    onLogout: () -> Unit = {},
    onBackClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    SettingsScreen(
        currentTheme = currentTheme,
        onThemeChange = onThemeChange,
        currentIcon = currentIcon,
        onIconChange = onIconChange,
        onLogout = onLogout,
        onBackClick = onBackClick,
        modifier = modifier,
    )
}

@Preview
@Composable
private fun SettingsScreenPreview() {
    FlowPreview(darkTheme = false) {
        SettingsContent(
            currentTheme = AppThemeMode.LIGHT,
        )
    }
}

@Preview
@Composable
private fun SettingsScreenDarkPreview() {
    FlowPreview(darkTheme = true) {
        SettingsContent(
            currentTheme = AppThemeMode.DARK,
        )
    }
}

@Composable
fun SettingsScreen(
    currentTheme: AppThemeMode,
    onThemeChange: (AppThemeMode) -> Unit,
    currentIcon: AppIconMode = AppIconMode.DEFAULT,
    onIconChange: (AppIconMode) -> Unit = {},
    onLogout: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    pushApi: me.floow.domain.api.PushTokensApi? = null,
) {
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showDataAndStorage by remember { mutableStateOf(false) }

    if (showDataAndStorage) {
        DataAndStorageScreen(onBackClick = { showDataAndStorage = false })
        return
    }

    PlatformBackHandler(enabled = true, onBack = onBackClick)

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("Выйти из аккаунта?") },
            text = { Text("Вы уверены, что хотите выйти?") },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    onLogout()
                }) {
                    Text("Выйти", color = LogoutRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        SettingsTopBar(onBackClick = onBackClick)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            ThemeSection(currentTheme = currentTheme, onThemeChange = onThemeChange)
            IconSection(currentIcon = currentIcon, onIconChange = onIconChange)
            if (pushApi != null) ChatPreviewSetting(pushApi)
            DataAndStorageSection(onClick = { showDataAndStorage = true })
        }

        Box(modifier = Modifier.navigationBarsPadding().padding(16.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(LogoutBg)
                    .clickable { showLogoutDialog = true }
                    .padding(horizontal = 10.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Выйти из аккаунта",
                    color = LogoutRed,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun SettingsTopBar(onBackClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(onClick = onBackClick) {
            Icon(
                imageVector = me.floow.assetboard.shared.AssetIconsAutoMirroredFilledArrowBack,
                contentDescription = "Назад",
                tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(FlowIconSize.Default),
            )
        }
        Text(
            text = "Настройки",
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ThemeSection(
    currentTheme: AppThemeMode,
    onThemeChange: (AppThemeMode) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp, horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = "Цвет темы", color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(
                text = "Выбери тему, которая тебе по душе",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ThemeCard(
                label = "Системная",
                icon = me.floow.assetboard.shared.AssetIconsFilledBrightnessAuto,
                selected = currentTheme == AppThemeMode.SYSTEM,
                onClick = { onThemeChange(AppThemeMode.SYSTEM) },
                modifier = Modifier.weight(1f)
            )
            ThemeCard(
                label = "Светлая",
                icon = me.floow.assetboard.shared.AssetIconsFilledLightMode,
                selected = currentTheme == AppThemeMode.LIGHT,
                onClick = { onThemeChange(AppThemeMode.LIGHT) },
                modifier = Modifier.weight(1f)
            )
            ThemeCard(
                label = "Темная",
                icon = me.floow.assetboard.shared.AssetIconsFilledDarkMode,
                selected = currentTheme == AppThemeMode.DARK,
                onClick = { onThemeChange(AppThemeMode.DARK) },
                modifier = Modifier.weight(1f)
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ThemeCard(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.outline
    val textColor = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier
            .border(2.dp, borderColor, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(FlowIconSize.Default)
        )
        Text(
            text = label,
            color = textColor,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun IconSection(
    currentIcon: AppIconMode,
    onIconChange: (AppIconMode) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp, horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Иконка приложения",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Иконка будет применена на домашнем экране",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppIconCard(
                label = "Обычная",
                icon = Res.drawable.flow_icon_default,
                selected = currentIcon == AppIconMode.DEFAULT,
                onClick = { onIconChange(AppIconMode.DEFAULT) },
                modifier = Modifier.weight(1f)
            )
            AppIconCard(
                label = "Тёмная",
                icon = Res.drawable.flow_icon_dark,
                selected = currentIcon == AppIconMode.DARK,
                onClick = { onIconChange(AppIconMode.DARK) },
                modifier = Modifier.weight(1f)
            )
            AppIconCard(
                label = "Хеллоуин",
                icon = Res.drawable.flow_icon_halloween,
                selected = currentIcon == AppIconMode.HALLOWEEN,
                onClick = { onIconChange(AppIconMode.HALLOWEEN) },
                modifier = Modifier.weight(1f)
            )
            AppIconCard(
                label = "Рождество",
                icon = Res.drawable.flow_icon_christmas,
                selected = currentIcon == AppIconMode.CHRISTMAS,
                onClick = { onIconChange(AppIconMode.CHRISTMAS) },
                modifier = Modifier.weight(1f)
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun AppIconCard(
    label: String,
    icon: org.jetbrains.compose.resources.DrawableResource,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
    val textColor = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier
            .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.foundation.Image(
                painter = painterResource(icon),
                contentDescription = label,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DataAndStorageSection(onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp, horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(text = "Данные и память", color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Автозагрузка медиа и кэш",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "Настройки сетей, лимиты, кэш аудио и видео",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = me.floow.assetboard.shared.AssetIconsAutoMirroredFilledArrowForwardIos,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlowIconSize.Status)
                )
            }
        }
    }
}

@Composable
private fun ChatPreviewSetting(api: me.floow.domain.api.PushTokensApi) {
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    suspend fun sync(value: Boolean?) {
        busy = true
        val result = api.chatPreview(value)
        if (result != null) enabled = result
        failed = result == null
        busy = false
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { sync(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Текст сообщений в уведомлениях", modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            androidx.compose.material3.Switch(
                checked = enabled == true, enabled = enabled != null && !busy,
                onCheckedChange = { scope.launch { sync(it) } },
            )
        }
        if (failed) TextButton(onClick = { scope.launch { sync(null) } }, enabled = !busy) {
            Text("Не удалось обновить. Повторить")
        }
    }
}
