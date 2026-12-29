package me.floow.shared.profile.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import me.floow.shared.image.PrefetchImageUrlsEffect
import me.floow.shared.profile.ui.model.ProfilePostItem
import me.floow.shared.profile.ui.segments.buttons.ProfileButtonsSegment
import me.floow.shared.profile.ui.segments.content.ProfileContentSegment
import me.floow.shared.profile.ui.segments.content.LocalProfilePostMenuHost
import me.floow.shared.profile.ui.segments.content.ProfilePostMenuAction
import me.floow.shared.profile.ui.segments.content.ProfilePostMenuAnchor
import me.floow.shared.profile.ui.segments.content.ProfilePostMenuPresentation
import me.floow.shared.profile.ui.segments.content.RenderProfilePostMenu
import me.floow.shared.profile.ui.segments.content.hasFailedUpload
import me.floow.shared.profile.ui.segments.content.profilePostMenuActions
import me.floow.shared.profile.ui.segments.summary.ProfileSummarySegment
import me.floow.shared.profile.uilogic.ProfilePostPendingMutationType
import me.floow.uikit.components.media.ProgressiveImage
import me.floow.uikit.components.media.transfer.PostMediaSourceSnapshot
import me.floow.uikit.util.formatPresenceStatusLabel

private data class PostMenuContext(
    val postId: String,
    val sourceSnapshot: PostMediaSourceSnapshot?,
    val anchor: ProfilePostMenuAnchor,
    val hostSize: IntSize,
)

private const val PROFILE_PREFETCH_POSTS_COUNT = 4
private val PROFILE_PREFETCH_POST_IMAGE_SIZE = IntSize(420, 560)

@Composable
fun ProfileScreenSuccessState(
    id: String,
    shortUsername: String?,
    avatarUri: String?,
    avatarThumb: String? = null,
    backgroundUri: String?,
    backgroundThumb: String? = null,
    displayName: String?,
    description: String?,
    totalLikesReceived: Int,
    isSelf: Boolean,
    posts: List<ProfilePostItem>,
    arePostsLoading: Boolean,
    arePostsError: Boolean,
    canLoadMorePosts: Boolean,
    isLoadingMorePosts: Boolean,
    isOnline: Boolean = false,
    lastSeenAtMillis: Long? = null,
    onProfileEditClick: () -> Unit,
    onAddPostButtonClick: () -> Unit,
    onMessageButtonClick: () -> Unit,
    onShareProfileClick: () -> Unit,
    onTopBarActionClick: () -> Unit,
    onSettingsClick: () -> Unit = {},
    onBackClick: () -> Unit,
    onPostClick: (String, PostMediaSourceSnapshot?) -> Unit,
    onEditPost: (String, PostMediaSourceSnapshot?) -> Unit = { _, _ -> },
    onSharePost: (String) -> Unit = {},
    onDeletePost: (String) -> Unit = {},
    onRetryPendingPost: (String) -> Unit = {},
    onLoadMorePosts: () -> Unit = {},
    controlsStatusBar: Boolean = true,
    modifier: Modifier = Modifier
) {
    val heroPrefetchUrls = remember(avatarUri, backgroundUri) {
        buildList {
            addAll(addProfileHeroPrefetchUrls(avatarUri))
            addAll(addProfileHeroPrefetchUrls(backgroundUri))
        }.distinct()
    }
    val postPrefetchUrls = remember(posts) {
        posts
            .take(PROFILE_PREFETCH_POSTS_COUNT)
            .flatMap { it.prefetchUrlsForProfile() }
            .distinct()
    }
    PrefetchImageUrlsEffect(
        urls = heroPrefetchUrls,
        size = null,
    )
    PrefetchImageUrlsEffect(
        urls = postPrefetchUrls,
        size = PROFILE_PREFETCH_POST_IMAGE_SIZE,
    )

    var postToDelete by remember(id, isSelf, controlsStatusBar) { mutableStateOf<ProfilePostItem?>(null) }
    var showMenuForPost by remember(id, isSelf, controlsStatusBar) { mutableStateOf<PostMenuContext?>(null) }
    var hostOriginInWindow by remember { mutableStateOf(Offset.Zero) }
    var hostSize by remember { mutableStateOf(IntSize.Zero) }
    val postsGridState = rememberLazyGridState()
    val latestPosts by rememberUpdatedState(posts)
    val menuContext = showMenuForPost
    val menuActions = menuContext
        ?.takeIf { it.hostSize == hostSize }
        ?.let { context -> posts.firstOrNull { it.id == context.postId } }
        ?.let { profilePostMenuActions(it, isSelf) }
        .orEmpty()

    LaunchedEffect(menuContext, menuActions.isEmpty(), postsGridState.isScrollInProgress) {
        if (menuContext != null && (menuActions.isEmpty() || postsGridState.isScrollInProgress)) {
            showMenuForPost = null
        }
    }

    val menuHost = LocalProfilePostMenuHost.current
    val menuOwner = remember(id) { Any() }
    val windowBounds = Rect(hostOriginInWindow, Size(hostSize.width.toFloat(), hostSize.height.toFloat()))
    val dismissMenu by rememberUpdatedState {
        showMenuForPost = null
        menuContext?.anchor?.restoreFocus?.invoke()
    }
    val handleMenuAction by rememberUpdatedState<(ProfilePostMenuAction) -> Unit> { action ->
        showMenuForPost = null
        val context = menuContext
        val post = context?.let { latestPosts.firstOrNull { post -> post.id == it.postId } }
        if (context != null && post != null && action in profilePostMenuActions(post, isSelf)) {
            when (action) {
                ProfilePostMenuAction.Share -> onSharePost(post.id)
                ProfilePostMenuAction.Edit -> onEditPost(post.id, context.sourceSnapshot)
                ProfilePostMenuAction.Retry -> onRetryPendingPost(post.id)
                ProfilePostMenuAction.Delete -> postToDelete = post
            }
        }
    }
    val presentation = remember(menuContext, menuActions, windowBounds) {
        if (menuContext == null || menuActions.isEmpty()) null else ProfilePostMenuPresentation(
            actions = menuActions,
            anchor = menuContext.anchor,
            contentBoundsInWindow = windowBounds,
            onDismissRequest = { dismissMenu() },
            onAction = { handleMenuAction(it) },
        )
    }
    if (menuHost != null) {
        SideEffect { menuHost.update(menuOwner, presentation) }
        DisposableEffect(menuHost, menuOwner) {
            onDispose { menuHost.update(menuOwner, null) }
        }
    }

    postToDelete?.let { deletingPost ->
        val isFailed = deletingPost.hasFailedUpload()
        AlertDialog(
            onDismissRequest = { postToDelete = null },
            title = {
                Text(
                    when {
                        isFailed -> "Удалить пост?"
                        deletingPost.pendingMutationType == ProfilePostPendingMutationType.CREATE && deletingPost.optimisticState == "PENDING" -> "Отменить публикацию?"
                        deletingPost.optimisticState == null -> "Удалить пост?"
                        else -> "Удалить из очереди?"
                    }
                )
            },
            text = {
                Text(
                    when {
                        isFailed -> "Пост не будет опубликован"
                        deletingPost.pendingMutationType == ProfilePostPendingMutationType.CREATE && deletingPost.optimisticState == "PENDING" -> "Пост будет удалён из очереди отправки"
                        deletingPost.optimisticState == null -> "Это действие нельзя отменить"
                        else -> "Пост не будет опубликован"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (isSelf && latestPosts.any { it.id == deletingPost.id }) {
                            onDeletePost(deletingPost.id)
                        }
                        postToDelete = null
                    }
                ) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { postToDelete = null }) { Text("Отмена") }
            }
        )
    }

    Box(
        modifier.fillMaxSize().onGloballyPositioned {
            hostOriginInWindow = it.positionInWindow()
            hostSize = it.size
        }
    ) {
        ProfilePager(
            postsGridState = postsGridState,
            hasPostsGrid = posts.isNotEmpty() && !arePostsError,
            controlsStatusBar = controlsStatusBar,
            modifier = Modifier.then(if (menuActions.isNotEmpty()) Modifier.clearAndSetSemantics {} else Modifier),
            header = { heroHeight ->
                Box(Modifier.fillMaxSize()) {
                    val fallbackPainter = ColorPainter(Color.DarkGray)
                    val backgroundModel = backgroundUri?.takeIf { it.isNotBlank() }
                    if (backgroundModel == null) {
                        Image(
                            painter = fallbackPainter,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        ProgressiveImage(
                            thumbUrl = backgroundThumb,
                            targetUrl = backgroundModel,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            placeholderColor = Color.DarkGray,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Black.copy(alpha = 0.5f), Color.Black),
                                    startY = 0f
                                )
                            )
                    )

                    val statusLabel = if (!isSelf) {
                        formatPresenceStatusLabel(
                            isOnline = isOnline,
                            lastSeenAtMillis = lastSeenAtMillis,
                        )
                    } else {
                        null
                    }

                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        ProfileScreenTopBar(
                            username = shortUsername,
                            isSelf = isSelf,
                            onShareClick = onTopBarActionClick,
                            onSettingsClick = onSettingsClick,
                            onBackClick = onBackClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            ProfileSummarySegment(
                                profileAvatarUri = avatarUri,
                                avatarThumb = avatarThumb,
                                displayName = displayName,
                                description = description,
                                totalLikesReceived = totalLikesReceived,
                                statusLabel = statusLabel,
                                modifier = Modifier.fillMaxSize(),
                                photoViewerEnabled = controlsStatusBar,
                            )
                        }

                        Spacer(Modifier.height(14.dp))

                        ProfileButtonsSegment(
                            isSelf = isSelf,
                            onAddPostButtonClick = onAddPostButtonClick,
                            onMessageButtonClick = {
                                if (!isSelf) onMessageButtonClick()
                            },
                            onEditButtonClick = onProfileEditClick,
                            onShareButtonClick = onShareProfileClick,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        val bottomSpacer = if (heroHeight >= 550.dp) 25.dp else (heroHeight * 0.045f).coerceIn(14.dp, 22.dp)
                        Spacer(Modifier.height(bottomSpacer))
                    }
                }
            },
            posts = { scrollEnabled ->
                ProfileContentSegment(
                    posts = posts,
                    arePostsLoading = arePostsLoading,
                    arePostsError = arePostsError,
                    canLoadMorePosts = canLoadMorePosts,
                    isLoadingMorePosts = isLoadingMorePosts,
                    onLoadMorePosts = onLoadMorePosts,
                    onRetryPendingPost = onRetryPendingPost,
                    onCancelPendingPost = onDeletePost,
                    gridState = postsGridState,
                    userScrollEnabled = scrollEnabled,
                    isSelf = isSelf,
                    elevatedPostId = menuContext?.postId,
                    activeForeground = menuContext?.anchor?.foreground?.takeIf { menuActions.isNotEmpty() },
                    onPostLongClick = { postId, sourceSnapshot, anchor ->
                        if (controlsStatusBar && !postsGridState.isScrollInProgress) {
                            showMenuForPost = PostMenuContext(postId, sourceSnapshot, anchor, hostSize)
                        }
                    },
                    onPostClick = { postId, sourceSnapshot ->
                        if (posts.firstOrNull { it.id == postId }?.isOptimistic == false) {
                            onPostClick(postId, sourceSnapshot)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            },
        )
        if (menuHost == null && presentation != null) {
            RenderProfilePostMenu(presentation, windowBounds, Modifier.matchParentSize())
        }
    }
}

private fun addProfileHeroPrefetchUrls(rawUrl: String?): List<String> {
    val normalized = rawUrl?.trim().orEmpty()
    if (normalized.isBlank()) return emptyList()
    return listOf(normalized)
}
