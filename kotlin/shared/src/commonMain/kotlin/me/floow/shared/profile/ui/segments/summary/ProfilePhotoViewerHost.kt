package me.floow.shared.profile.ui.segments.summary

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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import me.floow.uikit.components.media.viewer2.FullscreenImageViewer
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerAction
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerModel
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerState
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.rememberFullscreenImageViewerState
import me.floow.uikit.components.media.viewer2.reduce
import me.floow.uikit.components.media.viewer2.viewerSourceRevealProgress

internal val LocalProfilePhotoViewer = staticCompositionLocalOf<ProfilePhotoViewer?> { null }

/** The source avatar and fullscreen canvas share one window and one untransformed viewport. */
@Composable
fun ProfilePhotoViewerHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val viewer = rememberFullscreenImageViewerState()
    val host = remember(viewer) { ProfilePhotoViewer(viewer) }
    Box(modifier.fillMaxSize().onGloballyPositioned { host.viewport = it }) {
        val profileAccessibility = if (viewer.visible) Modifier.semantics { hideFromAccessibility() } else Modifier
        Box(Modifier.fillMaxSize().then(profileAccessibility)) {
            CompositionLocalProvider(LocalProfilePhotoViewer provides host, content = content)
        }
        val model = host.model
        if (model != null && viewer.visible) {
            FullscreenImageViewer(
                model = model,
                state = viewer,
                onAction = host::reduce,
                modifier = Modifier.fillMaxSize().zIndex(1f).semantics { paneTitle = "Фото профиля" }.pointerInput(Unit) {
                    // Keep taps on the viewer during its opening/closing, without intercepting
                    // its buttons, pan/zoom, or vertical dismiss.
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
                    }
                },
            )
        }
    }
}

internal class ProfilePhotoViewer(private val state: FullscreenImageViewerState) {
    var viewport: LayoutCoordinates? = null
    val isVisible: Boolean get() = state.visible
    private var owner: Any? = null
    var model: FullscreenImageViewerModel? by mutableStateOf(null)
        private set

    fun open(
        sourceOwner: Any,
        photo: String,
        title: String,
        preview: Painter?,
        source: (LayoutCoordinates) -> SharedImageOrigin?,
    ) {
        if (state.visible) return
        owner = sourceOwner
        fun currentOrigin(): SharedImageOrigin? = viewport?.takeIf { it.isAttached }?.let(source)
        model = FullscreenImageViewerModel(
            images = listOf(photo),
            title = title,
            subtitleProvider = { "" },
            openingPainter = preview,
            originForPage = { currentOrigin() },
            retainOpeningOriginOnClose = false,
            keepPreviewUntilDecoded = true,
        )
        reduce(FullscreenImageViewerAction.Open(0, currentOrigin()))
    }

    fun supplyPreview(sourceOwner: Any, photo: String?, preview: Painter) {
        val request = model ?: return
        if (owner === sourceOwner && request.images.firstOrNull() == photo && request.openingPainter == null) {
            model = request.copy(openingPainter = preview)
        }
    }

    fun reduce(action: FullscreenImageViewerAction) {
        state.reduce(action, 1)
        if (action == FullscreenImageViewerAction.CloseAnimationFinished) {
            owner = null
            model = null
        }
    }

    fun dismissCurrent() {
        if (state.visible) reduce(FullscreenImageViewerAction.CloseAnimationFinished)
    }

    fun dismiss(sourceOwner: Any) {
        if (owner === sourceOwner) reduce(FullscreenImageViewerAction.CloseAnimationFinished)
    }

    fun sourceAlpha(sourceOwner: Any, photo: String?): Float {
        if (model?.images?.firstOrNull() != photo || owner !== sourceOwner) return 1f
        return when (state.phase) {
            ViewerPhase.Closed -> 1f
            ViewerPhase.Opening, ViewerPhase.Opened -> if (state.openOrigin == null) 1f else 0f
            ViewerPhase.Closing -> when {
                state.closeOrigin != null -> viewerSourceRevealProgress(
                    phase = state.phase,
                    sceneProgress = state.transitionProgress,
                )
                state.openOrigin != null -> state.transitionProgress
                else -> 1f
            }
        }
    }
}
