package me.floow.shared.post.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.floow.domain.models.PostImageVariant
import me.floow.uikit.components.avatar.InitialAvatar
import me.floow.uikit.components.avatar.NetworkAvatar
import me.floow.uikit.components.media.ProgressiveImage
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.theme.FlowIconSize
import me.floow.uikit.theme.NinehedronShape
import me.floow.uikit.util.overlayHorizontalSwipeZone

@Composable
internal fun ProfileModalFeedTextContent(
    description: String?,
    timeLabel: String,
    linkColor: Color,
    onProfileTagClick: (String) -> Unit,
    onPostLinkClick: (String, String) -> Unit,
    onCommentsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!description.isNullOrBlank()) {
            val (title, body) = extractTitleAndBody(description)
            if (title.isNotBlank()) {
                SharedLinkifiedText(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    linkColor = linkColor,
                    onProfileTagClick = onProfileTagClick,
                    onPostLinkClick = onPostLinkClick,
                )
            }
            if (body.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    SharedLinkifiedText(
                        text = body,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        linkColor = linkColor,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                        onProfileTagClick = onProfileTagClick,
                        onPostLinkClick = onPostLinkClick,
                        onTextClick = onCommentsClick,
                    )
                    if (timeLabel.isNotBlank()) {
                        Text(
                            text = timeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            } else if (timeLabel.isNotBlank()) {
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
    }
}

@Composable
internal fun ProfileModalFeedPostFooter(
    commentsCount: Int,
    commentersPreview: List<String>,
    onCommentsClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .padding(bottom = 6.dp),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        PostCommentsFooterRow(
            commentsCount = commentsCount,
            commentersPreview = commentersPreview,
            avatarBorderColor = MaterialTheme.colorScheme.surfaceContainer,
            rowHeight = 52.dp,
            onCommentsClick = onCommentsClick,
        )
    }
}

@Composable
internal fun PostCommentsFooter(
    commentsCount: Int,
    commentersPreview: List<String>,
    onCommentsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            thickness = 1.dp
        )
        PostCommentsFooterRow(
            commentsCount = commentsCount,
            commentersPreview = commentersPreview,
            avatarBorderColor = MaterialTheme.colorScheme.background,
            rowHeight = 56.dp,
            onCommentsClick = onCommentsClick,
        )
    }
}

@Composable
private fun PostCommentsFooterRow(
    commentsCount: Int,
    commentersPreview: List<String>,
    avatarBorderColor: Color,
    rowHeight: Dp,
    onCommentsClick: () -> Unit,
) {
    val previewAvatars = commentersPreview.toPostCommenterAvatarUiModels(limit = 3)
    val avatarSize = 28.dp
    val overlapStep = 12.dp
    val avatarsGroupWidth =
        if (previewAvatars.isEmpty()) 0.dp else avatarSize + overlapStep * (previewAvatars.size - 1)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeight)
            .clickable { onCommentsClick() },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (previewAvatars.isNotEmpty()) {
                Box(Modifier.width(avatarsGroupWidth)) {
                    previewAvatars.forEachIndexed { index, avatar ->
                        val avatarModifier = Modifier
                            .offset(x = overlapStep * index)
                            .border(1.2.dp, avatarBorderColor, NinehedronShape)
                            .size(avatarSize)
                        when (avatar) {
                            is PostCommenterAvatarUiModel.Remote -> {
                                NetworkAvatar(
                                    name = avatar.fallbackName,
                                    avatarModel = avatar.url,
                                    modifier = avatarModifier,
                                    size = avatarSize,
                                    shape = NinehedronShape,
                                )
                            }
                            is PostCommenterAvatarUiModel.Initial -> {
                                InitialAvatar(
                                    name = avatar.name,
                                    modifier = avatarModifier,
                                    size = avatarSize,
                                    shape = NinehedronShape,
                                )
                            }
                        }
                    }
                }
            }
            Text(
                text = "$commentsCount комментариев",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = me.floow.assetboard.shared.AssetIconsAutoMirroredFilledKeyboardArrowRight,
            contentDescription = "Открыть комментарии",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlowIconSize.Compact),
        )
    }
}

@Composable
internal fun PostImageGallery(
    imageUrls: List<String>,
    imageVariants: List<PostImageVariant> = emptyList(),
    initialPainters: Map<Int, Painter>? = null,
    pagerState: PagerState,
    hapticFeedback: HapticFeedback,
    pagerZoneKey: String,
    postId: String,
    onOriginChanged: (Int, SharedImageOrigin?) -> Unit,
    onPainterReady: (Int, Painter) -> Unit,
    aspectRatioForPage: (Int) -> Float?,
    onImageClick: (Int, Painter?) -> Unit,
    hiddenSourceKey: String?,
    hiddenSourceRevealProgress: Float,
    modifier: Modifier = Modifier
) {
    if (imageUrls.size <= 1) {
        PostGalleryImageFrame(
            page = 0,
            imageUrl = imageUrls.firstOrNull(),
            thumbUrl = imageVariants.firstOrNull()?.thumbUrl,
            initialPainter = initialPainters?.get(0),
            postId = postId,
            clickEnabled = imageUrls.isNotEmpty(),
            hapticFeedback = hapticFeedback,
            onOriginChanged = onOriginChanged,
            onPainterReady = onPainterReady,
            aspectRatioForPage = aspectRatioForPage,
            onImageClick = onImageClick,
            hiddenSourceKey = hiddenSourceKey,
            hiddenSourceRevealProgress = hiddenSourceRevealProgress,
            modifier = modifier.aspectRatio(3f / 4f),
        )
        return
    }

    Column(modifier = modifier) {
        HorizontalPager(
            state = pagerState,
            pageSpacing = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .background(Color.Black)
                .overlayHorizontalSwipeZone(
                    zoneKey = pagerZoneKey,
                    atStart = pagerState.currentPage == 0,
                )
        ) { page ->
            PostGalleryImageFrame(
                page = page,
                imageUrl = imageUrls.getOrNull(page),
                thumbUrl = imageVariants.getOrNull(page)?.thumbUrl,
                initialPainter = initialPainters?.get(page),
                postId = postId,
                clickEnabled = true,
                hapticFeedback = hapticFeedback,
                onOriginChanged = onOriginChanged,
                onPainterReady = onPainterReady,
                aspectRatioForPage = aspectRatioForPage,
                onImageClick = onImageClick,
                hiddenSourceKey = hiddenSourceKey,
                hiddenSourceRevealProgress = hiddenSourceRevealProgress,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Spacer(modifier = Modifier.size(8.dp))

        PagerDots(
            totalDots = imageUrls.size,
            selectedIndex = pagerState.currentPage,
            dotSize = 6.dp,
            selectedDotSize = 8.dp
        )
    }
}

@Composable
private fun PostGalleryImageFrame(
    page: Int,
    imageUrl: String?,
    thumbUrl: String?,
    initialPainter: Painter?,
    postId: String,
    clickEnabled: Boolean,
    hapticFeedback: HapticFeedback,
    onOriginChanged: (Int, SharedImageOrigin?) -> Unit,
    onPainterReady: (Int, Painter) -> Unit,
    aspectRatioForPage: (Int) -> Float?,
    onImageClick: (Int, Painter?) -> Unit,
    hiddenSourceKey: String?,
    hiddenSourceRevealProgress: Float,
    modifier: Modifier = Modifier,
) {
    val sourceKey = remember(postId, page) { "post_gallery_${postId}_$page" }
    var bounds by remember(sourceKey) { mutableStateOf<Rect?>(null) }
    var painter by remember(sourceKey, initialPainter) { mutableStateOf<Painter?>(initialPainter) }
    var aspectRatio by remember(sourceKey) { mutableStateOf<Float?>(null) }

    LaunchedEffect(bounds, aspectRatio, sourceKey) {
        val rect = bounds ?: return@LaunchedEffect
        onOriginChanged(
            page,
            rect.toPostGalleryOrigin(
                sourceKey = sourceKey,
                imageAspectRatio = aspectRatio ?: aspectRatioForPage(page),
            ),
        )
    }

    Box(
        modifier = modifier
            .background(Color.Black)
            .onGloballyPositioned { coordinates ->
                bounds = coordinates.boundsInWindow()
            }
            .clickable(enabled = clickEnabled && hiddenSourceKey != sourceKey) {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onImageClick(page, painter)
            }
    ) {
        if (initialPainter != null && painter == null) {
            Image(
                painter = initialPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (!imageUrl.isNullOrBlank()) {
            ProgressiveImage(
                thumbUrl = thumbUrl,
                targetUrl = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                placeholderColor = Color.Transparent,
                onPainterChanged = { p ->
                    if (p != null) {
                        painter = p
                        aspectRatio = resolvePainterAspectRatioOrNull(p)
                        onPainterReady(page, p)
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = sourceAlphaForTransition(sourceKey, hiddenSourceKey, hiddenSourceRevealProgress)
                    },
            )
        }
    }
}

@Composable
private fun PagerDots(
    totalDots: Int,
    selectedIndex: Int,
    dotSize: Dp,
    selectedDotSize: Dp,
    modifier: Modifier = Modifier
) {
    Row(
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        repeat(totalDots) { index ->
            val size = if (index == selectedIndex) selectedDotSize else dotSize
            val color = if (index == selectedIndex) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
            Box(
                modifier = Modifier
                    .size(size)
                    .background(color, RoundedCornerShape(50))
            )
            if (index < totalDots - 1) {
                Spacer(modifier = Modifier.width(6.dp))
            }
        }
    }
}

@Composable
internal fun VerticalDivider(
    color: Color,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier = modifier
            .width(1.dp)
            .height(18.dp)
            .background(color)
    )
}
