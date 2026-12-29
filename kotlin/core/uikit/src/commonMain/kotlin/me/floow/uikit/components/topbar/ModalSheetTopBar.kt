package me.floow.uikit.components.topbar

import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun ModalSheetTopBar(
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier,
    titleText: AnnotatedString? = null,
    titleString: String? = null,
    titleTextStyle: TextStyle = MaterialTheme.typography.titleMedium,
    action: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(FlowIconSize.TopBar)
                .clickable(onClick = onCloseClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = me.floow.assetboard.coreuikit.AssetIconsFilledClose,
                contentDescription = "Закрыть",
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(FlowIconSize.TopBar)
            )
        }

        if (titleText != null) {
            Text(
                text = titleText,
                style = titleTextStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        } else if (titleString != null) {
            Text(
                text = titleString,
                style = titleTextStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        } else {
            Box(Modifier.weight(1f))
        }

        action()
    }
}

@Preview
@Composable
private fun ModalSheetTopBarPreview() {
    FlowPreview(darkTheme = false) {
        ModalSheetTopBar(
            onCloseClick = {},
            titleString = "Действия с постом",
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Preview
@Composable
private fun ModalSheetTopBarDarkPreview() {
    FlowPreview(darkTheme = true) {
        ModalSheetTopBar(
            onCloseClick = {},
            titleString = "Настройки чата",
            modifier = Modifier.fillMaxWidth()
        )
    }
}
