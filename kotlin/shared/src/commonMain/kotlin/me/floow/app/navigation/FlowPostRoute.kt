package me.floow.app.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.PostsRepository
import me.floow.domain.models.Post
import me.floow.domain.models.PostAuthor
import me.floow.domain.models.PostCategories
import me.floow.domain.models.PostContent
import me.floow.domain.values.ProfileName
import me.floow.domain.values.ProfileUsername
import me.floow.shared.post.ui.PostScreen
import me.floow.shared.post.ui.PostScreenModel
import me.floow.shared.post.ui.PostScreenPresentation
import me.floow.shared.profile.ui.model.ProfilePostItem
import me.floow.uikit.components.loading.FlowLoadingIndicator
import me.floow.uikit.components.media.transfer.PostMediaTransferStore
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import org.koin.compose.koinInject

internal fun Post.toPostScreenModel(seed: PostScreenModel? = null): PostScreenModel {
    val safeSeed = seed?.takeIf { it.postId == id }
    // The profile supplied known ownership. A generic posts response does not carry it.
    val inheritedOwnership = safeSeed?.isSelf == true &&
        (safeSeed.authorId == author.id || safeSeed.authorId in setOf("me", "self"))

    return PostScreenModel(
        postId = id,
        imageUrls = content.imageUrls,
        imageVariants = content.imageVariants,
        description = content.description,
        authorId = author.id,
        authorName = author.name?.value,
        authorUsername = author.username?.value,
        authorAvatarUrl = author.avatarUrl,
        authorAvatarThumb = author.avatarThumb,
        category = category,
        likesCount = likesCount,
        commentsCount = commentsCount,
        commentersPreview = commentersPreview,
        createdAtLabel = safeSeed?.createdAtLabel,
        topBarCreatedAtLabel = safeSeed?.topBarCreatedAtLabel,
        isSelf = inheritedOwnership,
    )
}

internal fun PostScreenModel.toPost(): Post {
    return Post(
        id = postId,
        author = PostAuthor(
            id = authorId,
            name = authorName?.let { runCatching { ProfileName.create(it) }.getOrNull() },
            username = authorUsername?.let { runCatching { ProfileUsername.create(it) }.getOrNull() },
            avatarUrl = authorAvatarUrl,
            avatarThumb = authorAvatarThumb,
        ),
        content = PostContent(
            imageUrls = imageUrls,
            description = description,
            imageVariants = imageVariants,
        ),
        category = category ?: PostCategories.TECH,
        createdAt = 0L,
        likesCount = likesCount,
        commentsCount = commentsCount,
        commentersPreview = commentersPreview,
    )
}

private fun PostScreenModel.toProfilePostItem(): ProfilePostItem {
    return ProfilePostItem(
        id = postId,
        description = description,
        lqUrl = imageUrls.firstOrNull(),
        previewUrl = imageUrls.firstOrNull(),
        fullUrl = imageUrls.firstOrNull(),
        viewerUrls = imageUrls,
        previewUrls = imageUrls,
        likesCount = likesCount,
        commentsCount = commentsCount,
        commentersPreview = commentersPreview,
        category = category,
    )
}

@Composable
internal fun FlowPostRoute(
    postId: String,
    presentation: PostPresentation = PostPresentation.ProfileModal,
    cachedPost: Post? = null,
    initialModel: PostScreenModel? = null,
    onBackClick: () -> Unit,
    onProfileClick: (userId: String) -> Unit,
    onCommentsClick: (postId: String) -> Unit,
    onEditPost: (ProfilePostItem) -> Unit = {},
    onDeletePost: () -> Unit = onBackClick,
    deletePostRequest: (suspend (String) -> Unit)? = null,
    onPresentFullscreenViewer: ((HostedFullscreenImageViewer?) -> Unit)? = null,
    onPostCached: ((Post) -> Unit)? = null,
    onProfileModalScrollAtTopChanged: (Boolean) -> Unit = {},
    topBarModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    val postsRepository = koinInject<PostsRepository>()
    val postMediaTransferStore = koinInject<PostMediaTransferStore>()
    val scope = rememberCoroutineScope()

    val seededModel = initialModel?.takeIf { it.postId == postId }
    var postModel by remember(postId, seededModel) {
        val initial = seededModel ?: cachedPost?.toPostScreenModel()
        mutableStateOf(initial?.copy(
            mediaTransferSnapshot = initial.mediaTransferSnapshot ?: postMediaTransferStore.peek(postId)
        ))
    }
    var isLoading by remember(postId) { mutableStateOf(postModel == null) }
    var errorMessage by remember(postId) { mutableStateOf<String?>(null) }

    LaunchedEffect(postId, seededModel) {
        if (postModel == null) {
            isLoading = true
        }
        val result = try {
            postsRepository.getPostById(postId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (postModel == null) errorMessage = "Не удалось загрузить пост"
            isLoading = false
            return@LaunchedEffect
        }
        when (val res = result) {
            is GetDataResponse.Success<Post> -> {
                val post = res.data
                onPostCached?.invoke(post)
                postModel = post.toPostScreenModel(seededModel).copy(
                    mediaTransferSnapshot = postModel?.mediaTransferSnapshot ?: postMediaTransferStore.peek(postId)
                )
                isLoading = false
            }
            is GetDataResponse.Error -> {
                if (postModel == null) {
                    errorMessage = "Не удалось загрузить пост"
                }
                isLoading = false
            }
        }
    }

    val currentModel = postModel
    when {
        currentModel != null -> {
            PostScreen(
                model = currentModel,
                onBackClick = onBackClick,
                onProfileClick = onProfileClick,
                onCommentsClick = { snapshot ->
                    snapshot?.let(postMediaTransferStore::save)
                    onPostCached?.invoke(currentModel.toPost())
                    onCommentsClick(currentModel.postId)
                },
                onShareClick = {
                    val url = me.floow.domain.deeplink.DeepLinkUrls.postUrl(
                        postId = currentModel.postId,
                        username = currentModel.authorUsername
                    )
                    me.floow.shared.platform.systemShareText(url)
                },
                onEditPost = {
                    if (currentModel.isSelf) onEditPost(currentModel.toProfilePostItem())
                },
                onDeletePost = delete@{
                    if (!currentModel.isSelf) return@delete
                    scope.launch {
                        if (deletePostRequest != null) deletePostRequest(currentModel.postId)
                        else postsRepository.deletePost(currentModel.postId)
                        onDeletePost()
                    }
                },
                onPresentFullscreenViewer = onPresentFullscreenViewer,
                onProfileModalScrollAtTopChanged = onProfileModalScrollAtTopChanged,
                topBarModifier = topBarModifier,
                presentation = when (presentation) {
                    PostPresentation.FullScreen -> PostScreenPresentation.FullscreenLegacy
                    PostPresentation.ProfileModal -> PostScreenPresentation.ProfileModal
                },
                modifier = modifier,
            )
        }
        isLoading -> {
            Box(
                modifier = modifier.background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                FlowLoadingIndicator()
            }
        }
        errorMessage != null -> {
            Box(
                modifier = modifier.background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = errorMessage.orEmpty(),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }
}
