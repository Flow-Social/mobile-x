package me.floow.shared.profile.ui.segments.summary

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.no_display_name
import me.floow.app.navigation.ProfileHeaderPart
import me.floow.app.navigation.profileHeaderTransitionModifier
import me.floow.shared.profile.ui.LikesLabel
import me.floow.uikit.components.avatar.InitialAvatar
import me.floow.uikit.components.media.ProgressiveImage
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.components.media.viewer2.SourceImageScaleMode
import me.floow.uikit.theme.LocalTypography
import me.floow.uikit.theme.getFlowStarShape
import org.jetbrains.compose.resources.stringResource

@Composable
fun AvatarUsernameProfileSummaryPage(
    profileAvatarUri: String?,
    avatarThumb: String? = null,
    displayName: String?,
    totalLikesReceived: Int,
    statusLabel: String?,
    modifier: Modifier = Modifier,
    photoViewerEnabled: Boolean = true,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier,
    ) {
        ProfilePhotoAvatar(
            avatarUrl = profileAvatarUri,
            avatarThumb = avatarThumb,
            displayName = displayName.orEmpty(),
            viewerEnabled = photoViewerEnabled,
        )

        Spacer(Modifier.height(16.dp))

        Text(
            text = displayName ?: stringResource(Res.string.no_display_name),
            style = LocalTypography.current.profileName,
            color = Color.White,
            modifier = profileHeaderTransitionModifier(ProfileHeaderPart.Name),
        )

        if (!statusLabel.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = statusLabel,
                style = LocalTypography.current.bodyMedium,
                color = Color.White.copy(alpha = 0.8f),
                modifier = profileHeaderTransitionModifier(ProfileHeaderPart.Status),
            )
        }

        Spacer(Modifier.height(24.dp))

        LikesLabel(
            onClick = {},
            totalLikesReceived = totalLikesReceived,
        )
    }
}

@Composable
private fun ProfilePhotoAvatar(
    avatarUrl: String?,
    avatarThumb: String?,
    displayName: String,
    viewerEnabled: Boolean,
) {
    val shape = remember { getFlowStarShape() }
    val photo = avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: avatarThumb?.trim()?.takeIf { it.isNotEmpty() }
    val host = LocalProfilePhotoViewer.current
    val owner = remember { Any() }
    var painter by remember(photo, avatarThumb) { mutableStateOf<Painter?>(null) }
    var avatarCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val currentPhoto by rememberUpdatedState(photo)
    val currentPainter by rememberUpdatedState(painter)
    LaunchedEffect(host, viewerEnabled) {
        if (!viewerEnabled) host?.dismiss(owner)
    }
    LaunchedEffect(host, painter, photo) {
        val decodedPreview = painter ?: return@LaunchedEffect
        if (viewerEnabled) host?.supplyPreview(owner, photo, decodedPreview)
    }
    DisposableEffect(host) {
        onDispose { host?.dismiss(owner) }
    }

    Box(
        modifier = profileHeaderTransitionModifier(ProfileHeaderPart.Avatar)
            .onGloballyPositioned { avatarCoordinates = it }
            .size(150.dp)
            .graphicsLayer { alpha = host?.sourceAlpha(owner, photo) ?: 1f }
            .clip(shape)
            .border(4.dp, Color.White, shape)
            .testTag("profile_photo_avatar")
            .clickable(enabled = viewerEnabled && photo != null && host != null,
                onClickLabel = "Открыть фото профиля",
            ) {
                if (photo != null && host != null) {
                    host.open(owner, photo, displayName, painter) { viewport ->
                        if (currentPhoto == photo) {
                            avatarCoordinates?.profilePhotoOrigin(viewport, currentPainter, shape)
                        } else null
                    }
                }
            },
    ) {
        InitialAvatar(
            name = displayName,
            size = 150.dp,
            shape = shape,
            textColor = Color.White,
            textStyle = LocalTypography.current.profileName,
            modifier = Modifier.fillMaxSize(),
        )

        if (photo != null) {
            ProgressiveImage(
                thumbUrl = avatarThumb,
                targetUrl = avatarUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                placeholderColor = Color.Transparent,
                onPainterChanged = { painter = it },
            )
        }
    }
}

private fun LayoutCoordinates.profilePhotoOrigin(
    viewport: LayoutCoordinates,
    painter: Painter?,
    shape: Shape,
): SharedImageOrigin? {
    if (!isAttached || !viewport.isAttached || painter == null) return null
    val full = viewport.localBoundingBoxOf(this, clipBounds = false)
    val clipped = viewport.localBoundingBoxOf(this, clipBounds = true)
    val rect = profilePhotoBoundsInViewer(full, clipped, Offset.Zero, Size(viewport.size.width.toFloat(), viewport.size.height.toFloat()))
        ?: return null
    val size = painter.intrinsicSize
    val aspect = if (size.isSpecified && size.width > 0f && size.height > 0f &&
        size.width.isFinite() && size.height.isFinite()
    ) size.width / size.height else rect.width / rect.height
    return SharedImageOrigin(
        sourceKey = "profile_photo",
        rectInWindow = rect,
        aspectRatio = aspect,
        sourceScaleMode = SourceImageScaleMode.Crop,
        sourceShape = shape,
    )
}

internal fun profilePhotoBoundsInViewer(full: Rect, clipped: Rect, toViewer: Offset, viewerSize: Size): Rect? {
    if (full.isEmpty || clipped.isEmpty || !toViewer.isSpecified || !viewerSize.isSpecified ||
        full.width - clipped.width > 1f || full.height - clipped.height > 1f
    ) return null
    val rect = full.translate(toViewer)
    if (!rect.left.isFinite() || !rect.top.isFinite() || !rect.right.isFinite() || !rect.bottom.isFinite()) return null
    if (rect.left < -1f || rect.top < -1f || rect.right > viewerSize.width + 1f || rect.bottom > viewerSize.height + 1f) {
        return null
    }
    return rect
}
