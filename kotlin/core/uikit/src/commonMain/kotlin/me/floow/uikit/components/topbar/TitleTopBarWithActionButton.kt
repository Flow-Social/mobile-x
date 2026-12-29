package me.floow.uikit.components.topbar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.TextButton
import me.floow.uikit.theme.LocalTypography
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

/** Consistent start/end gutter for title and chat bars without consuming vertical insets. */
@Composable
internal fun Modifier.topBarContentInsets(start: androidx.compose.ui.unit.Dp = 16.dp): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(start = start, end = 16.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TitleTopBarWithActionButton(
    titleText: String,
    actionButton: @Composable () -> Unit,
    titleTextStyle: TextStyle? = null,
    showDivider: Boolean = true,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.background(MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(TopAppBarDefaults.TopAppBarExpandedHeight)
                .topBarContentInsets(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = titleText,
                overflow = TextOverflow.Ellipsis,
                style = titleTextStyle ?: LocalTypography.current.titleLarge,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )

            actionButton()
        }

        if (showDivider) {
            HorizontalDivider()
        }
    }
}

@Preview
@Composable
private fun TitleTopBarWithActionButtonPreview() {
    FlowPreview(darkTheme = false) {
        TitleTopBarWithActionButton(
            titleText = "Настройки",
            actionButton = {
                TextButton(onClick = {}) {
                    Text("Готово")
                }
            }
        )
    }
}

@Preview
@Composable
private fun TitleTopBarWithActionButtonDarkPreview() {
    FlowPreview(darkTheme = true) {
        TitleTopBarWithActionButton(
            titleText = "Настройки",
            actionButton = {
                TextButton(onClick = {}) {
                    Text("Готово")
                }
            }
        )
    }
}
