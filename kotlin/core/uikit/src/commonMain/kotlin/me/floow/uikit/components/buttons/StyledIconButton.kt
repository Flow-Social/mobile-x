package me.floow.uikit.components.buttons

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun SolidOvalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val containerColor = if (isDark) Color(0xFF26282E) else Color(0xFFF4F4F4)
    val contentColor = if (isDark) Color.White else Color(0xFF1E2024)
    val borderTop = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.04f)
    val borderBottom = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.08f)

    StyledIconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        buttonSize = FlowIconSize.RoundButton,
        containerColor = containerColor,
        contentColor = contentColor,
        borderTopColor = borderTop,
        borderBottomColor = borderBottom,
        icon = icon,
    )
}

@Composable
fun ImageCircularIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    StyledIconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        buttonSize = FlowIconSize.RoundButton,
        containerColor = Color.White.copy(alpha = 0.20f),
        contentColor = Color.White,
        borderTopColor = Color.White.copy(alpha = 0.30f),
        borderBottomColor = Color.White.copy(alpha = 0.05f),
        icon = icon,
    )
}

@Composable
private fun StyledIconButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    buttonSize: Dp = FlowIconSize.RoundButton,
    containerColor: Color,
    contentColor: Color,
    borderTopColor: Color,
    borderBottomColor: Color,
    icon: @Composable () -> Unit,
) {
    FilledIconButton(
        onClick = onClick,
        modifier = modifier.size(buttonSize),
        enabled = enabled,
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(listOf(borderTopColor, borderBottomColor)),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
    }
}

@Preview
@Composable
private fun StyledIconButtonPreview() {
    FlowPreview(darkTheme = false) {
        Row(modifier = Modifier.padding(16.dp)) {
            SolidOvalIconButton(onClick = {}) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    modifier = Modifier.size(FlowIconSize.Default)
                )
            }
            Spacer(Modifier.width(16.dp))
            ImageCircularIconButton(onClick = {}) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    modifier = Modifier.size(FlowIconSize.Default)
                )
            }
        }
    }
}

@Preview
@Composable
private fun StyledIconButtonDarkPreview() {
    FlowPreview(darkTheme = true) {
        Row(modifier = Modifier.padding(16.dp)) {
            SolidOvalIconButton(onClick = {}) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    modifier = Modifier.size(FlowIconSize.Default)
                )
            }
            Spacer(Modifier.width(16.dp))
            ImageCircularIconButton(onClick = {}) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    modifier = Modifier.size(FlowIconSize.Default)
                )
            }
        }
    }
}
