package me.floow.shared.main.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.floow.domain.deeplink.DeepLinkUrls
import me.floow.shared.platform.systemShareText
import me.floow.shared.post.ui.PostScreenModel
import me.floow.shared.preview.PreviewFixtures
import me.floow.shared.profile.ui.ProfileScreenSuccessState
import me.floow.shared.profile.ui.model.ProfilePostItem
import me.floow.shared.profile.uilogic.ProfileMessageTarget
import me.floow.shared.profile.uilogic.ProfileScreenState
import me.floow.shared.profile.uilogic.ProfileStateHolder
import me.floow.shared.profile.uilogic.edit.EditProfileOverlayData
import me.floow.shared.profile.uilogic.shareProfileSlug
import me.floow.shared.profile.uilogic.toActionContext
import me.floow.shared.profile.uilogic.toEditProfileOverlayData
import me.floow.shared.profile.uilogic.toMessageTarget
import me.floow.shared.profile.uilogic.toPostScreenModel
import me.floow.uikit.components.loading.FlowLoadingIndicator
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun ProfileScreen(
    stateHolder: ProfileStateHolder,
    modifier: Modifier = Modifier,
    onAddPostButtonClick: () -> Unit = {},
    onProfileEditClick: (EditProfileOverlayData) -> Unit = {},
    onMessageButtonClick: (ProfileMessageTarget) -> Unit = {},
    onShareProfileClick: (String) -> Unit = {},
    onBumpClick: (slug: String) -> Unit = {},
    onEditPost: (ProfilePostItem) -> Unit = {},
    onOpenPost: (PostScreenModel) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onBackClick: () -> Unit = {},
    controlsStatusBar: Boolean = true,
) {
    val state by stateHolder.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(stateHolder) {
        stateHolder.loadIfNeeded()
    }

    ProfileContent(
        state = state,
        modifier = modifier,
        onAddPostButtonClick = onAddPostButtonClick,
        onProfileEditClick = onProfileEditClick,
        onMessageButtonClick = onMessageButtonClick,
        onShareProfileClick = onShareProfileClick,
        onBumpClick = onBumpClick,
        onEditPost = onEditPost,
        onOpenPost = onOpenPost,
        onSharePost = { postId, username -> systemShareText(DeepLinkUrls.postUrl(postId, username)) },
        onRetryPendingPost = { postId ->
            scope.launch {
                stateHolder.retryPendingPost(postId)
            }
        },
        onDeletePost = { postId ->
            scope.launch {
                stateHolder.deletePost(postId)
            }
        },
        onLoadMorePosts = stateHolder::loadMorePosts,
        onSettingsClick = onSettingsClick,
        onBackClick = onBackClick,
        controlsStatusBar = controlsStatusBar,
    )
}

@Composable
fun ProfileContent(
    state: ProfileScreenState,
    modifier: Modifier = Modifier,
    onAddPostButtonClick: () -> Unit = {},
    onProfileEditClick: (EditProfileOverlayData) -> Unit = {},
    onMessageButtonClick: (ProfileMessageTarget) -> Unit = {},
    onShareProfileClick: (String) -> Unit = {},
    onBumpClick: (slug: String) -> Unit = {},
    onEditPost: (ProfilePostItem) -> Unit = {},
    onOpenPost: (PostScreenModel) -> Unit = {},
    onSharePost: (String, String?) -> Unit = { _, _ -> },
    onRetryPendingPost: (String) -> Unit = {},
    onDeletePost: (String) -> Unit = {},
    onLoadMorePosts: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onBackClick: () -> Unit = {},
    controlsStatusBar: Boolean = true,
) {
    when (state) {
        ProfileScreenState.Loading -> {
            Box(modifier = modifier.fillMaxSize()) {
                FlowLoadingIndicator(modifier = Modifier.align(Alignment.Center))
            }
        }

        is ProfileScreenState.Error -> {
            Box(modifier = modifier.fillMaxSize()) {
                Text(
                    text = state.message,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }

        is ProfileScreenState.Success -> {
            val actionContext = state.toActionContext()
            ProfileScreenSuccessState(
                id = state.id,
                shortUsername = state.shortUsername,
                avatarUri = state.avatarUri,
                avatarThumb = state.avatarThumb,
                backgroundUri = state.backgroundUri,
                backgroundThumb = state.backgroundThumb,
                displayName = state.displayName,
                description = state.description,
                totalLikesReceived = state.totalLikesReceived,
                isSelf = state.isSelf,
                posts = state.posts,
                arePostsLoading = state.arePostsLoading,
                arePostsError = state.arePostsError,
                canLoadMorePosts = state.canLoadMorePosts,
                isLoadingMorePosts = state.isLoadingMorePosts,
                isOnline = state.isOnline,
                lastSeenAtMillis = state.lastSeenAtMillis,
                onProfileEditClick = {
                    onProfileEditClick(actionContext.toEditProfileOverlayData())
                },
                onAddPostButtonClick = onAddPostButtonClick,
                onMessageButtonClick = { onMessageButtonClick(actionContext.toMessageTarget()) },
                onShareProfileClick = { onShareProfileClick(actionContext.shareProfileSlug()) },
                onTopBarActionClick = {
                    if (state.isSelf) {
                        onBumpClick(actionContext.shareProfileSlug())
                    } else {
                        onShareProfileClick(actionContext.shareProfileSlug())
                    }
                },
                onBackClick = onBackClick,
                onSettingsClick = onSettingsClick,
                onPostClick = { postId, sourceSnapshot ->
                    state.toPostScreenModel(postId, sourceSnapshot)?.let(onOpenPost)
                },
                onEditPost = { postId, _ ->
                    state.posts.firstOrNull { it.id == postId }?.let(onEditPost)
                },
                onSharePost = { postId -> onSharePost(postId, state.shortUsername) },
                onRetryPendingPost = onRetryPendingPost,
                onDeletePost = onDeletePost,
                onLoadMorePosts = onLoadMorePosts,
                controlsStatusBar = controlsStatusBar,
                modifier = modifier
            )
        }
    }
}

@Preview
@Composable
private fun ProfileContentPreview() {
    FlowPreview(darkTheme = false) {
        ProfileContent(
            state = PreviewFixtures.mockProfileStateSuccess
        )
    }
}

@Preview
@Composable
private fun ProfileContentDarkEmptyPreview() {
    FlowPreview(darkTheme = true) {
        ProfileContent(
            state = PreviewFixtures.mockProfileStateEmpty
        )
    }
}

@Preview
@Composable
private fun ProfileContentLoadingPreview() {
    FlowPreview(darkTheme = false) {
        ProfileContent(
            state = PreviewFixtures.mockProfileStateLoading
        )
    }
}

@Preview
@Composable
private fun ProfileContentErrorDarkPreview() {
    FlowPreview(darkTheme = true) {
        ProfileContent(
            state = PreviewFixtures.mockProfileStateError
        )
    }
}
