package me.floow.uikit.components.media.viewer2

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import kotlin.math.abs
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import me.floow.uikit.util.overlayHorizontalSwipeZone
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import kotlin.math.roundToInt
import me.floow.uikit.platform.PlatformBackHandler

private const val OPEN_DURATION_MS = 280
private const val CLOSE_DURATION_MS = 220
private val TelegramCloseEasing = CubicBezierEasing(0f, 0f, 0.2f, 1f)
private const val CROSSFADE_MS = 60
private const val FINISH_HOLD_FRAMES = 0
private const val MAX_STATUS_BAR_ALPHA = 0.22f
private const val MAX_NAV_BAR_ALPHA = 0.12f

private enum class TransitionActorState {
    OpeningShared,
    OpeningFallback,
    Opened,
    ClosingShared,
    ClosingFallback
}

private data class TransitionSnapshot(
    val painter: Painter,
    val aspectRatio: Float,
    val page: Int,
    val phase: ViewerPhase
)

private data class DisplaySnapshot(
    val painter: Painter,
    val geometry: ViewerImageGeometry,
    val aspectRatio: Float,
    val page: Int
)

@Composable
fun FullscreenImageViewer(
    model: FullscreenImageViewerModel,
    state: FullscreenImageViewerState,
    onAction: (FullscreenImageViewerAction) -> Unit,
    sharedTransitionSpec: FullscreenImageViewerSharedTransitionSpec? = null,
    modifier: Modifier = Modifier,
    thumbnailUrls: List<String>? = null,
    trailingMenu: (@Composable (page: Int) -> Unit)? = null,
) {
    if (state.phase == ViewerPhase.Closed || model.images.isEmpty()) return

    val context = LocalPlatformContext.current
    val imageCount = model.images.size
    val profilePhotoFlight = model.keepPreviewUntilDecoded && imageCount == 1
    val dismissThresholdPx = mediaTransitionDismissThresholdPx(LocalDensity.current)
    val sceneAnim = remember { Animatable(0f) }
    var imageOpenProgressAtClose by remember { mutableStateOf(1f) }
    var heroDrawRectAtClose by remember { mutableStateOf<Rect?>(null) }
    // Galleries still share their motion with pager/chrome. A profile photo has a single
    // actor during flight; reading its progress here would recompose the entire viewer.
    val transitionScene = if (profilePhotoFlight && state.phase != ViewerPhase.Opened) null
    else resolveMediaTransitionScene(
        phase = state.phase,
        transitionProgress = state.transitionProgress,
        dismissOffsetY = state.dismissOffsetY,
        closeSceneStartProgress = state.closeSceneStartProgress,
        dismissThresholdPx = dismissThresholdPx
    )
    val sceneProgress = transitionScene?.sceneProgress ?: 0f
    val actorProgress = when (state.phase) {
        ViewerPhase.Closing -> if (profilePhotoFlight) 0f else state.transitionProgress.coerceIn(0f, 1f)
        else -> sceneProgress
    }
    val pagePainters = remember { mutableStateMapOf<Int, Painter>() }
    val pageFirstFrameReady = remember { mutableStateMapOf<Int, Boolean>() }
    val frozenPageAspects = remember(model.images) { mutableStateMapOf<Int, Float>() }
    val pagerState = rememberPagerState(
        initialPage = state.page.coerceIn(0, imageCount - 1),
        pageCount = { imageCount }
    )
    val useSharedTransition = false

    val backdropOpacity = {
        viewerBackdropOpacity(
            state.phase, state.transitionProgress, state.closeSceneStartProgress,
            mediaTransitionDismissProgressForOffset(state.dismissOffsetY, dismissThresholdPx),
        )
    }

    var initialCloseVelocity by remember { mutableStateOf(0f) }
    var requestClose by remember { mutableStateOf<(Float?, Float?) -> Unit>({ _, _ -> }) }
    PlatformBackHandler(enabled = state.visible) { requestClose(null, null) }

    LaunchedEffect(state.phase) {
        if (state.phase == ViewerPhase.Closed) {
            state.dismissOffsetY = 0f
        }
        when (state.phase) {
            ViewerPhase.Opening -> {
                sceneAnim.snapTo(0f)
                state.updateTransitionProgress(0f)
                sceneAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = OPEN_DURATION_MS, easing = FastOutSlowInEasing)
                ) {
                    state.updateTransitionProgress(value)
                }
                state.updateTransitionProgress(1f)
                repeat(FINISH_HOLD_FRAMES) {
                    withFrameNanos { }
                }
                onAction(FullscreenImageViewerAction.OpenAnimationFinished)
            }

            ViewerPhase.Closing -> {
                sceneAnim.snapTo(0f)
                state.updateTransitionProgress(0f)
                val normVelocity = (kotlin.math.abs(initialCloseVelocity) / 1000f).coerceIn(0f, 5f)
                if (normVelocity > 0.1f) {
                    sceneAnim.animateTo(
                        targetValue = 1f,
                        initialVelocity = normVelocity,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = 500f
                        )
                    ) {
                        state.updateTransitionProgress(value.coerceIn(0f, 1f))
                    }
                } else {
                    sceneAnim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = 220,
                            easing = FastOutSlowInEasing
                        )
                    ) {
                        state.updateTransitionProgress(value.coerceIn(0f, 1f))
                    }
                }
                state.updateTransitionProgress(1f)
                repeat(FINISH_HOLD_FRAMES) {
                    withFrameNanos { }
                }
                initialCloseVelocity = 0f
                onAction(FullscreenImageViewerAction.CloseAnimationFinished)
            }

            ViewerPhase.Opened, ViewerPhase.Closed -> Unit
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .overlayHorizontalSwipeZone(state, atStart = false, blockOverlay = true, priority = 100)
    ) {
        val containerWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val fallbackAspect = containerWidthPx / containerHeightPx
        val currentPage = when (state.phase) {
            ViewerPhase.Closing -> state.page
            ViewerPhase.Opening,
            ViewerPhase.Opened,
            ViewerPhase.Closed -> pagerState.currentPage
        }.coerceIn(0, imageCount - 1)
        val currentPageAspect = remember(model, currentPage) {
            model.aspectRatioForPage(currentPage)?.coerceAtLeast(0.01f)
        }
        val neighborPages = remember(currentPage, imageCount) {
            listOf(currentPage - 1, currentPage + 1)
                .filter { it in 0 until imageCount }
        }
        val currentImageRaw = model.images[currentPage]
        // The avatar already supplies a decoded preview. The interactive viewer will
        // issue one viewport-sized request after landing; do not also decode an original.
        val asyncPainter = if (profilePhotoFlight) null else rememberAsyncImagePainter(model = currentImageRaw)
        val cachedPainter = pagePainters[currentPage]
        val openingPainter = model.openingPainter
        // A display snapshot is only consumed at close. Publishing each update as
        // Compose state would also invalidate its parent while a photo crossfades.
        val displaySnapshots = remember { mutableMapOf<Int, DisplaySnapshot>() }
        var currentAnimatedRect by remember { mutableStateOf<Rect?>(null) }
        var currentHeroDrawRect by remember { mutableStateOf<Rect?>(null) }
        val profileFlight = remember { ProfilePhotoFlightRef() }
        val closeDisplaySnapshot = displaySnapshots[currentPage]
        val actorState = rememberActorState(
            phase = state.phase,
            useSharedTransition = useSharedTransition,
            openOrigin = state.openOrigin,
            closeOrigin = state.closeOrigin
        )
        requestClose = request@{ dismissOffsetOverride, dismissVelocityOverride ->
            if (state.phase != ViewerPhase.Opening && state.phase != ViewerPhase.Opened) return@request
            val isStillOpening = state.phase == ViewerPhase.Opening
            imageOpenProgressAtClose = if (isStillOpening) state.transitionProgress else 1f
            val openingFrame = if (profilePhotoFlight && isStillOpening) {
                profileFlight.readFrame?.invoke(state.transitionProgress)
            } else null
            heroDrawRectAtClose = if (isStillOpening) openingFrame?.bitmap ?: currentHeroDrawRect else null
            initialCloseVelocity = dismissVelocityOverride ?: 0f
            val activePage = resolveActivePageForClose(
                isScrollInProgress = pagerState.isScrollInProgress,
                currentPage = pagerState.currentPage,
                targetPage = pagerState.targetPage,
                maxIndex = imageCount - 1
            )
            val origin = model.originForPage(activePage)
            val closeDismissOffset = dismissOffsetOverride ?: state.dismissOffsetY
            val closeDismissProgress = mediaTransitionDismissProgressForOffset(closeDismissOffset, dismissThresholdPx)
            val activeDisplaySnapshot = displaySnapshots[activePage]
            val aspect = (
                activeDisplaySnapshot?.aspectRatio?.coerceAtLeast(0.01f)
                    ?: frozenPageAspects[activePage]?.coerceAtLeast(0.01f)
                    ?: model.aspectRatioForPage(activePage)?.coerceAtLeast(0.01f)
                    ?: origin?.aspectRatio?.coerceAtLeast(0.01f)
                    ?: resolvePainterAspectRatio(pagePainters[activePage] ?: asyncPainter, fallbackAspect)
                ).coerceAtLeast(0.01f)
            val closeStart = if (state.phase == ViewerPhase.Opening) {
                openingFrame?.viewport ?: currentAnimatedRect
                    ?: resolveCloseStartRect(
                        state = state,
                        containerWidthPx = containerWidthPx,
                        containerHeightPx = containerHeightPx,
                        aspectRatio = aspect,
                        dismissProgress = closeDismissProgress,
                        dismissOffsetY = closeDismissOffset
                    )
            } else {
                if (kotlin.math.abs(closeDismissOffset) > 1f) {
                    resolveCloseStartRect(
                        state = state,
                        containerWidthPx = containerWidthPx,
                        containerHeightPx = containerHeightPx,
                        aspectRatio = aspect,
                        dismissProgress = closeDismissProgress,
                        dismissOffsetY = closeDismissOffset
                    )
                } else {
                    activeDisplaySnapshot?.geometry?.layoutRect
                        ?: resolveCloseStartRect(
                            state = state,
                            containerWidthPx = containerWidthPx,
                            containerHeightPx = containerHeightPx,
                            aspectRatio = aspect,
                            dismissProgress = closeDismissProgress,
                            dismissOffsetY = closeDismissOffset
                        )
                }
            }
            onAction(
                FullscreenImageViewerAction.RequestClose(
                    origin = origin,
                    page = activePage,
                    dismissProgressAtClose = if (state.phase == ViewerPhase.Opening) {
                        1f - imageOpenProgressAtClose
                    } else closeDismissProgress,
                    closeStartRect = closeStart
                )
            )
        }

        LaunchedEffect(state.phase) {
            if (state.phase == ViewerPhase.Opening) {
                pageFirstFrameReady.clear()
            }
        }
        LaunchedEffect(neighborPages, model.images, containerWidthPx, containerHeightPx) {
            if (neighborPages.isEmpty()) return@LaunchedEffect
            val imageLoader = SingletonImageLoader.get(context)
            val width = containerWidthPx.roundToInt().coerceAtLeast(1)
            val height = containerHeightPx.roundToInt().coerceAtLeast(1)
            neighborPages
                .flatMap { page -> prefetchViewerUrls(model.images[page]) }
                .distinct()
                .forEach { url ->
                    val request = ImageRequest.Builder(context)
                        .data(url)
                        .size(width, height)
                        .build()
                    imageLoader.enqueue(request)
                }
        }

        var persistentSnapshot by remember { mutableStateOf<TransitionSnapshot?>(null) }
        val shouldCaptureSnapshot = shouldCaptureSnapshot(
            phase = state.phase,
            actorState = actorState
        )
        if (shouldCaptureSnapshot) {
            if (persistentSnapshot?.phase != state.phase || persistentSnapshot?.page != currentPage) {
                persistentSnapshot = buildTransitionSnapshot(
                    phase = state.phase,
                    currentPage = currentPage,
                    openOrigin = state.openOrigin,
                    closeOrigin = state.closeOrigin,
                    displaySnapshot = closeDisplaySnapshot,
                    openingPainter = openingPainter,
                    cachedPainter = cachedPainter,
                    asyncPainter = asyncPainter,
                    preferredAspectRatio = currentPageAspect,
                    fallbackAspect = fallbackAspect
                )
            }
        } else if (state.phase == ViewerPhase.Closed) {
            persistentSnapshot = null
        }

        val transitionSnapshot = persistentSnapshot
        val currentPageReady = state.phase != ViewerPhase.Opening

        val transitionOrigin = when (state.phase) {
            ViewerPhase.Opening -> state.openOrigin
            ViewerPhase.Closing -> resolveViewerCloseOrigin(
                closeOrigin = state.closeOrigin,
                openOrigin = state.openOrigin,
                allowOpenOrigin = model.retainOpeningOriginOnClose && state.page == state.openPage,
            )
            ViewerPhase.Opened, ViewerPhase.Closed -> state.openOrigin
        }
        val transitionOriginRect = transitionOrigin?.contentRectInWindow ?: transitionOrigin?.rectInWindow
        val painterForAspect = cachedPainter ?: openingPainter ?: asyncPainter
        val painterAspect = painterForAspect?.let { p ->
            val size = p.intrinsicSize
            if (size.isSpecified && size.width.isFinite() && size.height.isFinite() && size.width > 0f && size.height > 0f) {
                (size.width / size.height).coerceAtLeast(0.01f)
            } else null
        }
        val activeAspect = when {
            transitionSnapshot != null -> transitionSnapshot.aspectRatio
            painterAspect != null -> painterAspect
            currentPageAspect != null -> currentPageAspect
            transitionOrigin != null && transitionOrigin.sourceScaleMode != SourceImageScaleMode.Crop -> transitionOrigin.aspectRatio.coerceAtLeast(0.01f)
            else -> transitionOrigin?.aspectRatio?.coerceAtLeast(0.01f)
                ?: resolvePainterAspectRatio(cachedPainter ?: asyncPainter, fallbackAspect)
        }
        if (state.visible) {
            val currentFrozen = frozenPageAspects[currentPage]
            if (currentFrozen == null) {
                frozenPageAspects[currentPage] = activeAspect
            } else if (painterAspect != null && kotlin.math.abs(currentFrozen - painterAspect) > 0.02f) {
                frozenPageAspects[currentPage] = painterAspect
            }
        }
        if (state.phase == ViewerPhase.Closed) {
            frozenPageAspects.clear()
            displaySnapshots.clear()
        }
        val endRect = computeFitRect(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            aspectRatio = activeAspect
        )
        val closeTargetRect = transitionOriginRect
        val isCloseOriginVisible = closeTargetRect != null &&
            closeTargetRect.bottom > 0f && closeTargetRect.top < containerHeightPx &&
            closeTargetRect.right > 0f && closeTargetRect.left < containerWidthPx
        val transitionRect = when (state.phase) {
            ViewerPhase.Opening -> {
                val start = transitionOriginRect
                if (start != null) lerpRect(start, endRect, actorProgress)
                else transformRect(endRect, scale = 0.94f + 0.06f * actorProgress, offset = Offset.Zero)
            }

            ViewerPhase.Closing -> {
                val start = state.closeStartRect ?: endRect
                if (isCloseOriginVisible) {
                    lerpRect(start, closeTargetRect, actorProgress)
                } else {
                    val centerEnd = transformRect(start, scale = 0.72f, offset = Offset.Zero)
                    lerpRect(start, centerEnd, actorProgress)
                }
            }

            ViewerPhase.Opened,
            ViewerPhase.Closed -> endRect
        }
        // The hero viewport may change its aspect as it expands. Move the bitmap between
        // two rectangles of its own aspect independently of that clipping viewport.
        val heroDrawRect = if (!profilePhotoFlight && transitionOrigin?.sourceShape != null && transitionOriginRect != null) {
            val crop = computeCropRectInBounds(transitionOriginRect, activeAspect)
            when (state.phase) {
                ViewerPhase.Opening -> lerpRect(crop, endRect, actorProgress)
                ViewerPhase.Closing -> if (isCloseOriginVisible) {
                    lerpRect(heroDrawRectAtClose ?: (state.closeStartRect ?: endRect), crop, actorProgress)
                } else null
                else -> null
            }
        } else null
        if (!profilePhotoFlight && state.phase == ViewerPhase.Opening) {
            currentAnimatedRect = transitionRect
            currentHeroDrawRect = heroDrawRect
        }
        val photoPhase = state.phase
        val profileOpeningOrigin = transitionOriginRect.takeIf {
            (photoPhase == ViewerPhase.Opening || photoPhase == ViewerPhase.Closing) &&
                (photoPhase != ViewerPhase.Closing || isCloseOriginVisible)
        }
        val currentProfileFrame: (Float) -> ProfilePhotoFlightFrame = { progress ->
            profilePhotoFlightFrame(
                phase = photoPhase,
                progress = progress,
                openedRect = endRect,
                origin = profileOpeningOrigin,
                bitmapAspect = activeAspect,
                closeStart = state.closeStartRect,
                closeBitmapStart = heroDrawRectAtClose,
                progressAtClose = imageOpenProgressAtClose,
            )
        }
        // Back can interrupt the opening flight before a pager exists. Read the exact
        // same crop/viewport interpolation as the draw node at the interrupt point.
        if (profilePhotoFlight && photoPhase == ViewerPhase.Opening) {
            androidx.compose.runtime.SideEffect { profileFlight.readFrame = currentProfileFrame }
        }
        val transitionCornerRadiusPx = when (state.phase) {
            ViewerPhase.Opening -> lerpFloat(
                start = transitionOrigin?.cornerRadiusPx ?: 0f,
                end = 0f,
                progress = actorProgress
            )
            ViewerPhase.Closing -> lerpFloat(
                start = 0f,
                end = transitionOrigin?.cornerRadiusPx ?: 0f,
                progress = actorProgress
            )
            ViewerPhase.Opened,
            ViewerPhase.Closed -> 0f
        }
        val transitionRotationZ = when (state.phase) {
            ViewerPhase.Opening -> lerpFloat(
                start = transitionOrigin?.rotationZ ?: 0f,
                end = 0f,
                progress = actorProgress
            )
            ViewerPhase.Closing -> lerpFloat(
                start = 0f,
                end = transitionOrigin?.rotationZ ?: 0f,
                progress = actorProgress
            )
            ViewerPhase.Opened,
            ViewerPhase.Closed -> 0f
        }
        val transitionFitBlend = when (state.phase) {
            ViewerPhase.Opening -> resolveTransitionFitBlend(
                sourceScaleMode = transitionOrigin?.sourceScaleMode ?: SourceImageScaleMode.Fit,
                progress = actorProgress
            )
            ViewerPhase.Closing -> resolveTransitionFitBlend(
                sourceScaleMode = transitionOrigin?.sourceScaleMode ?: SourceImageScaleMode.Fit,
                progress = imageOpenProgressAtClose * (1f - actorProgress)
            )
            ViewerPhase.Opened,
            ViewerPhase.Closed -> 1f
        }

        val contentAlpha = resolveContentTargetAlpha(
            actorState = actorState,
            currentPageReady = currentPageReady
        )
        val snapshotAlpha = resolveSnapshotTargetAlpha(
            actorState = actorState,
            hasSnapshot = transitionSnapshot != null,
            currentPageReady = currentPageReady
        )

        LaunchedEffect(actorState, currentPageReady, snapshotAlpha, transitionSnapshot) {
            if (
                actorState == TransitionActorState.Opened &&
                transitionSnapshot != null &&
                currentPageReady &&
                snapshotAlpha <= 0.01f
            ) {
                persistentSnapshot = null
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val alpha = backdropOpacity()
                        if (alpha > 0f) drawRect(Color.Black, alpha = alpha)
                    }
            )

            val showContentLayer = if (profilePhotoFlight) {
                true // Only the chrome is mounted in flight; the pager starts when we land.
            } else {
                state.phase == ViewerPhase.Opening || state.phase == ViewerPhase.Opened ||
                    (state.phase == ViewerPhase.Closing && (transitionSnapshot == null || state.transitionProgress < 0.95f))
            }
            if (showContentLayer) {
                ViewerContentLayer(
                    model = model,
                    state = state,
                    pagerState = pagerState,
                    sceneProgress = sceneProgress,
                    dismissProgress = transitionScene?.dismissProgress ?: 0f,
                    onAction = onAction,
                    onRequestClose = requestClose,
                    onPagePainterReady = { page, painter -> pagePainters[page] = painter },
                    onPageFirstFrameReady = { page -> pageFirstFrameReady[page] = true },
                    onPageDisplaySnapshot = { page, painter, geometry, aspectRatio ->
                        displaySnapshots[page] = DisplaySnapshot(
                            painter = painter,
                            geometry = geometry,
                            aspectRatio = aspectRatio,
                            page = page
                        )
                        frozenPageAspects[page] = aspectRatio
                    },
                    fallbackPainterForPage = { page ->
                        if (model.keepPreviewUntilDecoded && page == state.openPage && openingPainter != null) {
                            openingPainter
                        } else {
                            pagePainters[page]
                                ?: transitionSnapshot?.takeIf { it.page == page }?.painter
                                ?: if (page == state.page) openingPainter else null
                        }
                    },
                    targetAspectRatioForPage = { page ->
                        frozenPageAspects[page]
                            ?: model.aspectRatioForPage(page)?.coerceAtLeast(0.01f)
                    },
                    gesturesEnabled = state.phase == ViewerPhase.Opened,
                    sharedTransitionSpec = null,
                    dismissOffsetYProvider = { state.dismissOffsetY },
                    onDismissDrag = { state.dismissOffsetY = it },
                    contentAlpha = contentAlpha,
                    profilePhotoFlight = profilePhotoFlight,
                    thumbnailUrls = thumbnailUrls,
                    trailingMenu = trailingMenu,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .testTag("viewer_content_layer")
                )
            }

            ViewerStatusChrome(
                backdropOpacity = backdropOpacity,
                modifier = Modifier.align(Alignment.TopCenter).zIndex(3f),
            )

            if (profilePhotoFlight && transitionSnapshot != null && snapshotAlpha > 0f) {
                ProfilePhotoFlightLayer(
                    painter = transitionSnapshot.painter,
                    frame = { currentProfileFrame(state.transitionProgress) },
                    sourceShape = transitionOrigin?.sourceShape,
                    sourceSize = profileOpeningOrigin?.size,
                    modifier = Modifier.zIndex(2f).testTag("viewer_transition_layer"),
                )
            } else if (transitionSnapshot != null && snapshotAlpha > 0f) {
                ViewerTransitionLayer(
                    painter = transitionSnapshot.painter,
                    animatedRect = transitionRect,
                    painterAspectRatio = transitionSnapshot.aspectRatio,
                    cornerRadiusPx = transitionCornerRadiusPx,
                    rotationZ = transitionRotationZ,
                    fitBlend = transitionFitBlend,
                    mediaId = model.images.getOrNull(currentPage)
                        ?: transitionOrigin?.sourceKey
                        ?: "page:$currentPage",
                    phase = state.phase,
                    progress = actorProgress,
                    sourceScaleMode = transitionOrigin?.sourceScaleMode ?: SourceImageScaleMode.Fit,
                    sourceShape = transitionOrigin?.sourceShape,
                    sourceShapeReferenceSize = transitionOriginRect?.size,
                    heroBitmapRect = heroDrawRect,
                    shapeReleaseProgress = when (state.phase) {
                        ViewerPhase.Opening -> actorProgress
                        ViewerPhase.Closing -> imageOpenProgressAtClose * (1f - actorProgress)
                        else -> 1f
                    },
                    isVisible = snapshotAlpha > 0f,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(2f)
                        .testTag("viewer_transition_layer")
                        .graphicsLayer {
                            val centerFade = when {
                                state.phase == ViewerPhase.Closing && !isCloseOriginVisible -> 1f - actorProgress
                                state.phase == ViewerPhase.Opening && transitionOriginRect == null -> actorProgress
                                else -> 1f
                            }
                            alpha = snapshotAlpha * centerFade
                        }
                )
            }
        }
    }
}

private fun rememberActorState(
    phase: ViewerPhase,
    useSharedTransition: Boolean,
    openOrigin: SharedImageOrigin?,
    closeOrigin: SharedImageOrigin?
): TransitionActorState {
    return when (phase) {
        ViewerPhase.Opening -> {
            if (useSharedTransition && openOrigin != null) {
                TransitionActorState.OpeningShared
            } else {
                TransitionActorState.OpeningFallback
            }
        }

        ViewerPhase.Opened -> TransitionActorState.Opened

        ViewerPhase.Closing -> {
            if (useSharedTransition && closeOrigin != null) {
                TransitionActorState.ClosingShared
            } else {
                TransitionActorState.ClosingFallback
            }
        }

        ViewerPhase.Closed -> TransitionActorState.ClosingFallback
    }
}

private fun resolveActivePageForClose(
    isScrollInProgress: Boolean,
    currentPage: Int,
    targetPage: Int,
    maxIndex: Int
): Int {
    return if (isScrollInProgress) {
        targetPage.coerceIn(0, maxIndex)
    } else {
        currentPage.coerceIn(0, maxIndex)
    }
}

private fun shouldCaptureSnapshot(
    phase: ViewerPhase,
    actorState: TransitionActorState
): Boolean {
    return when (phase) {
        ViewerPhase.Opening -> true
        ViewerPhase.Closing -> true
        ViewerPhase.Opened,
        ViewerPhase.Closed -> false
    }
}

private fun buildTransitionSnapshot(
    phase: ViewerPhase,
    currentPage: Int,
    openOrigin: SharedImageOrigin?,
    closeOrigin: SharedImageOrigin?,
    displaySnapshot: DisplaySnapshot?,
    openingPainter: Painter?,
    cachedPainter: Painter?,
    asyncPainter: Painter?,
    preferredAspectRatio: Float?,
    fallbackAspect: Float
): TransitionSnapshot? {
    val snapshotOrigin = when (phase) {
        ViewerPhase.Opening -> openOrigin
        ViewerPhase.Closing -> closeOrigin
        ViewerPhase.Opened,
        ViewerPhase.Closed -> null
    }
    val closingDisplaySnapshot = displaySnapshot?.takeIf {
        phase == ViewerPhase.Closing && it.page == currentPage
    }
    val painter = closingDisplaySnapshot?.painter ?: openingPainter ?: cachedPainter ?: asyncPainter ?: return null
    val painterAspect = painter.let { p ->
        val size = p.intrinsicSize
        if (size.isSpecified && size.width.isFinite() && size.height.isFinite() && size.width > 0f && size.height > 0f) {
            (size.width / size.height).coerceAtLeast(0.01f)
        } else null
    }
    val aspectRatio = closingDisplaySnapshot?.aspectRatio
        ?: painterAspect
        ?: preferredAspectRatio
        ?: snapshotOrigin?.aspectRatio
        ?: fallbackAspect
        .coerceAtLeast(0.01f)
    return TransitionSnapshot(
        painter = painter,
        aspectRatio = aspectRatio,
        page = currentPage,
        phase = phase
    )
}

private fun resolveContentTargetAlpha(
    actorState: TransitionActorState,
    currentPageReady: Boolean
): Float {
    return when (actorState) {
        TransitionActorState.OpeningFallback -> 0f
        TransitionActorState.OpeningShared -> 0f
        TransitionActorState.Opened -> if (currentPageReady) 1f else 0f
        TransitionActorState.ClosingFallback,
        TransitionActorState.ClosingShared -> 0f
    }
}

private fun resolveSnapshotTargetAlpha(
    actorState: TransitionActorState,
    hasSnapshot: Boolean,
    currentPageReady: Boolean
): Float {
    return when (actorState) {
        TransitionActorState.OpeningFallback,
        TransitionActorState.ClosingFallback -> 1f
        TransitionActorState.Opened -> if (!hasSnapshot || currentPageReady) 0f else 1f
        TransitionActorState.OpeningShared,
        TransitionActorState.ClosingShared -> 1f
    }
}


private fun lerpFloat(start: Float, end: Float, progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return start + (end - start) * p
}

private fun resolveTransitionFitBlend(
    sourceScaleMode: SourceImageScaleMode,
    progress: Float
): Float {
    if (sourceScaleMode == SourceImageScaleMode.Fit) return 1f
    return progress.coerceIn(0f, 1f)
}

private fun resolveCloseStartRect(
    state: FullscreenImageViewerState,
    containerWidthPx: Float,
    containerHeightPx: Float,
    aspectRatio: Float,
    dismissProgress: Float,
    dismissOffsetY: Float
): Rect {
    val baseRect = computeFitRect(
        containerWidthPx = containerWidthPx,
        containerHeightPx = containerHeightPx,
        aspectRatio = aspectRatio
    )
    val dismissScale = 1f - (dismissProgress * 0.08f)
    return transformRect(
        baseRect = baseRect,
        scale = state.zoom * dismissScale,
        offset = Offset(
            x = state.pan.x,
            y = state.pan.y + dismissOffsetY
        )
    )
}

private fun prefetchViewerUrls(rawUrl: String): List<String> {
    if (rawUrl.isBlank() || rawUrl.startsWith("/")) return emptyList()
    return listOf(rawUrl)
}

private fun resolvePainterAspectRatio(painter: Painter?, fallback: Float): Float {
    val size: Size = painter?.intrinsicSize ?: return fallback.coerceAtLeast(0.01f)
    val width = size.width
    val height = size.height
    return if (width.isFinite() && height.isFinite() && width > 0f && height > 0f) {
        (width / height).coerceAtLeast(0.01f)
    } else {
        fallback.coerceAtLeast(0.01f)
    }
}

@Composable
fun FullscreenImageViewerContent(
    model: FullscreenImageViewerModel = FullscreenImageViewerModel(
        images = listOf("https://images.unsplash.com/photo-1517841905240-472988babdf9?w=800"),
        title = "Фотография",
        subtitleProvider = { "14:20" },
        aspectRatioForPage = { 0.75f },
    ),
    state: FullscreenImageViewerState = rememberFullscreenImageViewerState(
        phase = ViewerPhase.Opened,
        page = 0,
        chromeVisible = true,
    ),
    onAction: (FullscreenImageViewerAction) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    FullscreenImageViewer(
        model = model,
        state = state,
        onAction = onAction,
        modifier = modifier,
    )
}

@Preview
@Composable
private fun FullscreenImageViewerPreview() {
    FlowPreview(darkTheme = true) {
        FullscreenImageViewerContent()
    }
}
