package me.floow.uikit.components.media.viewer2

import androidx.compose.foundation.layout.size

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun ViewerTopBar(
    title: String,
    subtitle: String,
    countText: String,
    onBackClick: () -> Unit,
    onMenuClick: () -> Unit,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    trailingMenu: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            // Paint through the inset; only lay the controls out below it. A fill on the padded
            // child creates a hard horizontal jump across the photo at the system-bar boundary.
            .background(
                Brush.verticalGradient(
                    0f to backgroundColor,
                    0.55f to backgroundColor.copy(alpha = backgroundColor.alpha * 0.8f),
                    1f to backgroundColor.copy(alpha = 0f),
                )
            )
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(
                    imageVector = me.floow.assetboard.coreuikit.AssetIconsAutoMirroredFilledArrowBack,
                    contentDescription = "Назад",
                    tint = Color.White,
                        modifier = Modifier.size(FlowIconSize.TopBar)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp, end = 8.dp)
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (countText.isNotBlank()) {
                Text(
                    text = countText,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.width(4.dp))
            }

            Box {
                IconButton(onClick = onMenuClick) {
                    Icon(
                        imageVector = me.floow.assetboard.coreuikit.AssetIconsFilledMoreVert,
                        contentDescription = "Действия с фотографией",
                        tint = Color.White,
                        modifier = Modifier.size(FlowIconSize.TopBar),
                    )
                }
                trailingMenu?.invoke()
            }
        }
    }
}

@Preview
@Composable
private fun ViewerTopBarPreview() {
    FlowPreview(darkTheme = false) {
        ViewerTopBar(
            title = "Лера",
            subtitle = "24 марта в 16:30",
            countText = "1 из 4",
            onBackClick = {},
            onMenuClick = {},
            backgroundColor = Color.Black.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Preview
@Composable
private fun ViewerTopBarDarkPreview() {
    FlowPreview(darkTheme = true) {
        ViewerTopBar(
            title = "Богдан",
            subtitle = "Вчера в 20:15",
            countText = "3 из 10",
            onBackClick = {},
            onMenuClick = {},
            backgroundColor = Color.Black.copy(alpha = 0.8f),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
