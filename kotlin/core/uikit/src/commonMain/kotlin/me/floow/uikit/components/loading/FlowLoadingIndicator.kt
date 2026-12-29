package me.floow.uikit.components.loading

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

const val FLOW_LOADING_INDICATOR_TAG = "flow_loading_indicator"

object FlowLoadingIndicatorDefaults {
    val Size: Dp = 48.dp
}

@Composable
fun FlowLoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color = platformFlowLoadingIndicatorColor(),
) {
    PlatformFlowLoadingIndicator(
        modifier = modifier,
        color = color,
    )
}

@Composable
fun FlowInlineLoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color = platformFlowLoadingIndicatorColor(),
) {
    CircularProgressIndicator(
        modifier = modifier.size(20.dp).testTag(FLOW_LOADING_INDICATOR_TAG),
        color = color,
        strokeWidth = 2.dp,
    )
}

@Composable
internal expect fun PlatformFlowLoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color,
)

@Composable
internal expect fun platformFlowLoadingIndicatorColor(): Color

@Preview
@Composable
private fun FlowLoadingIndicatorPreview() {
    FlowPreview(darkTheme = false) {
        FlowLoadingIndicator()
    }
}

@Preview
@Composable
private fun FlowInlineLoadingIndicatorDarkPreview() {
    FlowPreview(darkTheme = true) {
        FlowInlineLoadingIndicator()
    }
}
