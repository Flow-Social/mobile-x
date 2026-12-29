package me.floow.shared.profile.ui.segments.content

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics

internal data class ProfilePostMenuPresentation(
    val actions: List<ProfilePostMenuAction>,
    val anchor: ProfilePostMenuAnchor,
    val contentBoundsInWindow: Rect,
    val onDismissRequest: () -> Unit,
    val onAction: (ProfilePostMenuAction) -> Unit,
)

internal val LocalProfilePostMenuHost = staticCompositionLocalOf<ProfilePostMenuHostState<ProfilePostMenuPresentation>?> { null }

internal class ProfilePostMenuHostState<T : Any> {
    var presentation by mutableStateOf<T?>(null)
        private set
    private var owner: Any? = null

    fun update(source: Any, menu: T?) {
        if (menu == null && owner !== source) return
        owner = source.takeIf { menu != null }
        presentation = menu
    }
}

/** Keeps the tab bar in the scrim while the post keeps its original graphics layer. */
@Composable
internal fun ProfilePostMenuHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val host = remember { ProfilePostMenuHostState<ProfilePostMenuPresentation>() }
    var windowBounds by remember { mutableStateOf(Rect.Zero) }
    Box(
        modifier.fillMaxSize().onGloballyPositioned { coordinates ->
            windowBounds = Rect(
                coordinates.positionInWindow(),
                Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()),
            )
        },
    ) {
        val menu = host.presentation
        Box(
            if (menu != null) Modifier.semantics { hideFromAccessibility() } else Modifier,
        ) {
            CompositionLocalProvider(LocalProfilePostMenuHost provides host, content = content)
        }
        if (menu != null) {
            RenderProfilePostMenu(menu, windowBounds, Modifier.matchParentSize())
        }
    }
}

@Composable
internal fun RenderProfilePostMenu(
    menu: ProfilePostMenuPresentation,
    hostBoundsInWindow: Rect,
    modifier: Modifier = Modifier,
) {
    if (hostBoundsInWindow.isEmpty) return
    val toHost = -hostBoundsInWindow.topLeft
    val hostBounds = Rect(Offset.Zero, hostBoundsInWindow.size)
    ProfilePostMenu(
        actions = menu.actions,
        anchorRect = menu.anchor.boundsInWindow.translate(toHost).intersect(hostBounds),
        sourceBounds = menu.anchor.sourceBoundsInWindow.translate(toHost),
        contentBounds = menu.contentBoundsInWindow.translate(toHost),
        hostBounds = hostBounds,
        foreground = menu.anchor.foreground,
        onDismissRequest = menu.onDismissRequest,
        onAction = menu.onAction,
        modifier = modifier,
    )
}
