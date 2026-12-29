package me.floow.uikit.chat.components.videocircle

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun VideoCircleShell(
    size: Dp = 192.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.10f)),
    )
}

@Preview
@Composable
private fun VideoCircleShellPreview() {
    FlowPreview(darkTheme = false) {
        Box(modifier = Modifier.padding(24.dp)) {
            VideoCircleShell(size = 192.dp)
        }
    }
}

@Preview
@Composable
private fun VideoCircleShellDarkPreview() {
    FlowPreview(darkTheme = true) {
        Box(modifier = Modifier.padding(24.dp)) {
            VideoCircleShell(size = 192.dp)
        }
    }
}

