package me.floow.uikit.components.buttons

import me.floow.uikit.theme.FlowIconSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun WideOutlinedIconButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    buttonWidth: Dp = 72.dp,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    OutlinedButton(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        enabled = enabled,
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
        modifier = modifier
            .width(buttonWidth)
            .height(40.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Box(
                modifier = Modifier.size(FlowIconSize.Compact),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
        }
    }
}

@Preview
@Composable
private fun WideOutlinedIconButtonPreview() {
    FlowPreview(darkTheme = false) {
        WideOutlinedIconButton(
            onClick = {},
            icon = {
                Icon(Icons.Filled.Add, contentDescription = null)
            }
        )
    }
}

@Preview
@Composable
private fun WideOutlinedIconButtonDarkPreview() {
    FlowPreview(darkTheme = true) {
        WideOutlinedIconButton(
            onClick = {},
            icon = {
                Icon(Icons.Filled.Add, contentDescription = null)
            }
        )
    }
}
