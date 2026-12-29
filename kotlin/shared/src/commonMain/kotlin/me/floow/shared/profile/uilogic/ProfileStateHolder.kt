package me.floow.shared.profile.uilogic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import me.floow.domain.network.NetworkMonitor
import me.floow.domain.utils.currentTimeMillis
import me.floow.shared.profile.uilogic.edit.UpdatedProfileData
import me.floow.shared.profile.ui.model.ProfilePostItem

class ProfileStateHolder(
    private val repository: ProfileRepository,
    private val userId: String?,
    initialState: ProfileScreenState = ProfileScreenState.Loading,
    private val networkMonitor: NetworkMonitor? = null,
    scope: CoroutineScope? = null,
) {
    private val screenScope = CoroutineScope(
        (scope?.coroutineContext ?: Dispatchers.Default) + SupervisorJob(scope?.coroutineContext?.get(Job))
    )

    fun dispose() = screenScope.cancel()

    private companion object {
        const val POSTS_PAGE_SIZE = 20
        private const val REMOTE_REVALIDATE_TTL_MS = 60_000L
        const val SELF_USER_ID = "me"
        const val SELF_USER_ALIAS = "self"
    }

    private val isSelf = userId.isNullOrBlank() || userId == SELF_USER_ID || userId == SELF_USER_ALIAS

    private val _state = MutableStateFlow(resolveInitialState(initialState))
    val state: StateFlow<ProfileScreenState> = _state.asStateFlow()

    private var didLoad = _state.value is ProfileScreenState.Success && !(_state.value as ProfileScreenState.Success).arePostsLoading
    private var isLoading = false
    private var nextOffset = 0
    private var nextCursor: String? = null
    private var lastRemoteRefreshAtMs = 0L

    private fun resolveInitialState(passedInitial: ProfileScreenState): ProfileScreenState {
        if (passedInitial !is ProfileScreenState.Loading) {
            return passedInitial
        }
        if (isSelf) {
            val hotSelf = repository.observeSelfProfile().value
            if (hotSelf != null) {
                return hotSelf.toUiState(
                    arePostsLoading = false,
                    arePostsError = hotSelf.arePostsError,
                    isLoadingMorePosts = false,
                )
            }
        } else {
            val seed = userId?.let { repository.getHeaderSeed(it) }
            if (seed != null) {
                return ProfileScreenState.Success(
                    id = seed.userId,
                    shortUsername = seed.username,
                    avatarUri = seed.avatarUrl,
                    avatarThumb = seed.avatarThumb,
                    backgroundUri = null,
                    backgroundThumb = null,
                    displayName = seed.displayName,
                    description = null,
                    totalLikesReceived = 0,
                    isSelf = false,
                    isOnline = seed.isOnline ?: false,
                    lastSeenAtMillis = seed.lastSeenAtMillis,
                    posts = emptyList(),
                    arePostsLoading = true,
                    arePostsError = false,
                    canLoadMorePosts = false,
                    isLoadingMorePosts = false,
                )
            }
        }
        return passedInitial
    }

    init {
        if (isSelf) {
            screenScope.launch {
                repository.observeSelfProfile().collectLatest { payload ->
                    payload ?: return@collectLatest
                    val current = _state.value
                    if (current !is ProfileScreenState.Success || current.isSelf) {
                        didLoad = true
                        val updated = payload.toUiState(
                            arePostsLoading = false,
                            arePostsError = payload.arePostsError,
                            isLoadingMorePosts = false,
                        )
                        _state.value = if (current is ProfileScreenState.Success) updated.copy(
                            posts = current.posts,
                            canLoadMorePosts = current.canLoadMorePosts,
                            isLoadingMorePosts = current.isLoadingMorePosts,
                            arePostsError = current.arePostsError,
                        ) else updated
                    }
                }
            }
            screenScope.launch {
                repository.observeSelfPosts().collectLatest { posts ->
                    val current = _state.value as? ProfileScreenState.Success ?: return@collectLatest
                    if (!current.isSelf) return@collectLatest
                    _state.value = current.copy(posts = posts.map(::profilePostToUiModel))
                }
            }
        }
        networkMonitor?.let { monitor ->
            screenScope.launch {
                monitor.isOnline
                    .filter { it }
                    .collect {
                        when (val current = _state.value) {
                            is ProfileScreenState.Error -> load(force = true)
                            is ProfileScreenState.Success -> {
                                if (current.arePostsError) {
                                    load(force = true)
                                }
                            }
                            else -> Unit
                        }
                    }
            }
        }
        loadIfNeeded()
    }

    fun loadIfNeeded() {
        if (isLoading) return
        if (didLoad && shouldRevalidateRemote()) {
            load(force = true)
            return
        }
        if (didLoad) return
        load()
    }

    fun load(force: Boolean = false) {
        if (isLoading && !force) return
        isLoading = true
        screenScope.launch {
            val cachedInitial = runCatching { repository.loadCachedInitial(userId) }.getOrNull()
            if (cachedInitial != null) {
                didLoad = true
                nextOffset = cachedInitial.nextPostsOffset ?: countRemotePosts(cachedInitial.posts)
                nextCursor = cachedInitial.nextPostsCursor
                val cachedState = cachedInitial.toUiState(
                    arePostsLoading = false,
                    arePostsError = cachedInitial.arePostsError,
                    isLoadingMorePosts = false,
                )
                val openingHeader = _state.value as? ProfileScreenState.Success
                // A foreign profile can have cached posts but no cached header yet. Preserve
                // the avatar/name from the chat while the authoritative profile is being fetched.
                _state.value = if (!cachedState.isSelf && openingHeader != null && openingHeader.id == cachedState.id) {
                    val hasCachedPresence = cachedState.isOnline || cachedState.lastSeenAtMillis != null
                    cachedState.copy(
                        shortUsername = cachedState.shortUsername ?: openingHeader.shortUsername,
                        displayName = cachedState.displayName ?: openingHeader.displayName,
                        avatarUri = cachedState.avatarUri ?: openingHeader.avatarUri,
                        avatarThumb = cachedState.avatarThumb ?: openingHeader.avatarThumb.takeIf {
                            cachedState.avatarUri == null || cachedState.avatarUri == openingHeader.avatarUri
                        },
                        isOnline = if (hasCachedPresence) cachedState.isOnline else openingHeader.isOnline,
                        lastSeenAtMillis = if (hasCachedPresence) cachedState.lastSeenAtMillis else openingHeader.lastSeenAtMillis,
                    )
                } else cachedState
            } else if (!didLoad && _state.value !is ProfileScreenState.Success) {
                _state.value = ProfileScreenState.Loading
            }

            runCatching { repository.getProfile(userId) }
                .onSuccess { payload ->
                    didLoad = true
                    lastRemoteRefreshAtMs = currentTimeMillis()
                    nextOffset = payload.nextPostsOffset ?: countRemotePosts(payload.posts)
                    nextCursor = payload.nextPostsCursor
                    _state.value = payload.toUiState(
                        arePostsLoading = false,
                        arePostsError = payload.arePostsError,
                        isLoadingMorePosts = false,
                    )
                }
                .onFailure {
                    _state.value = when (val current = _state.value) {
                        is ProfileScreenState.Success -> current.copy(
                            arePostsLoading = false,
                            arePostsError = true,
                            isLoadingMorePosts = false,
                        )
                        else -> ProfileScreenState.Error(
                            message = it.message ?: "profile request failed"
                        )
                    }
                }
            isLoading = false
        }
    }

    private fun shouldRevalidateRemote(nowMs: Long = currentTimeMillis()): Boolean {
        return lastRemoteRefreshAtMs == 0L || nowMs - lastRemoteRefreshAtMs >= REMOTE_REVALIDATE_TTL_MS
    }

    fun loadMorePosts() {
        val current = _state.value as? ProfileScreenState.Success ?: return
        if (isLoading || !current.canLoadMorePosts || current.isLoadingMorePosts) return

        isLoading = true
        _state.value = current.copy(isLoadingMorePosts = true, arePostsError = false)
        screenScope.launch {
            runCatching {
                repository.getMorePosts(
                    userId = userId,
                    offset = nextOffset,
                    limit = POSTS_PAGE_SIZE,
                    before = nextCursor,
                )
            }.onSuccess { page ->
                val followingCursor = page.nextCursor?.takeIf { it != nextCursor }
                val followingOffset = page.nextOffset?.takeIf { nextCursor == null && it > nextOffset }
                nextCursor = followingCursor
                if (followingOffset != null) nextOffset = followingOffset
                val updatedState = (_state.value as? ProfileScreenState.Success) ?: current
                val combinedPosts = (updatedState.posts + page.posts.map(::profilePostToUiModel)).distinctBy { it.id }
                _state.value = updatedState.copy(
                    posts = combinedPosts,
                    canLoadMorePosts = followingCursor != null || followingOffset != null,
                    isLoadingMorePosts = false,
                    arePostsError = false,
                )
            }.onFailure {
                val updatedState = (_state.value as? ProfileScreenState.Success) ?: current
                _state.value = updatedState.copy(
                    isLoadingMorePosts = false,
                    arePostsError = true,
                )
            }
            isLoading = false
        }
    }

    fun insertCreatedPost(post: ProfilePost) {
        val current = _state.value as? ProfileScreenState.Success ?: return
        val createdItem = profilePostToUiModel(post)
        _state.value = current.copy(
            posts = listOf(createdItem) + current.posts.filterNot { existing -> existing.id == createdItem.id },
        )
    }

    fun replaceEditedPost(post: ProfilePost) {
        val current = _state.value as? ProfileScreenState.Success ?: return
        val updatedItem = profilePostToUiModel(post)
        _state.value = current.copy(
            posts = current.posts.map { item ->
                if (item.id == post.id) updatedItem else item
            }
        )
    }

    suspend fun deletePost(postId: String): Result<Unit> {
        val current = _state.value as? ProfileScreenState.Success
            ?: return Result.failure(IllegalStateException("Profile is not loaded"))
        val deletedPost = current.posts.firstOrNull { it.id == postId }
            ?: return Result.failure(IllegalArgumentException("Post not found"))
        _state.value = current.copy(
            posts = current.posts.filterNot { it.id == postId },
            totalLikesReceived = (current.totalLikesReceived - deletedPost.likesCount).coerceAtLeast(0),
        )
        return repository.deletePost(postId)
            .onFailure {
                load(force = true)
            }
    }

    suspend fun retryPendingPost(postId: String): Result<Unit> {
        val current = _state.value as? ProfileScreenState.Success
            ?: return Result.failure(IllegalStateException("Profile is not loaded"))
        return repository.retryPendingPost(postId)
            .onSuccess {
                _state.value = current.copy(
                    posts = current.posts.map { post ->
                        if (post.id == postId) {
                            post.copy(
                                optimisticState = ProfilePostOptimisticState.PENDING.name,
                                syncState = ProfilePostSyncState.PENDING,
                                lastSyncError = null,
                            )
                        } else post
                    }
                )
            }
    }

    fun updateProfileHeader(data: UpdatedProfileData) {
        val current = _state.value as? ProfileScreenState.Success ?: return
        _state.value = current.copy(
            displayName = data.name,
            shortUsername = data.username,
            description = data.bio,
            avatarUri = data.avatarUrl,
            avatarThumb = if (data.avatarUrl == current.avatarUri) current.avatarThumb else null,
            backgroundUri = data.backgroundUrl,
            backgroundThumb = if (data.backgroundUrl == current.backgroundUri) current.backgroundThumb else null,
        )
    }

    private fun ProfilePayload.toUiState(
        arePostsLoading: Boolean,
        arePostsError: Boolean,
        isLoadingMorePosts: Boolean,
    ): ProfileScreenState.Success {
        return ProfileScreenState.Success(
            id = id,
            shortUsername = shortUsername,
            avatarUri = avatarUrl,
            avatarThumb = avatarThumb,
            backgroundUri = backgroundUrl,
            backgroundThumb = backgroundThumb,
            displayName = displayName,
            description = description,
            totalLikesReceived = totalLikesReceived,
            isSelf = isSelf,
            isOnline = isOnline,
            lastSeenAtMillis = lastSeenAtMillis,
            posts = posts.map(::profilePostToUiModel),
            arePostsLoading = arePostsLoading,
            arePostsError = arePostsError,
            canLoadMorePosts = canLoadMorePosts,
            isLoadingMorePosts = isLoadingMorePosts,
        )
    }

}

internal fun profilePostToUiModel(post: ProfilePost): ProfilePostItem {
    val normalizedVariants = post.imageVariants.map { variant ->
        ProfileImageVariant(
            thumbUrl = variant.thumbUrl?.takeIf(String::isNotBlank),
            fullUrl = variant.fullUrl?.takeIf(String::isNotBlank),
        )
    }
    val fallbackUrls = post.imageUrls.filter(String::isNotBlank)
    val firstVariant = normalizedVariants.firstOrNull()
    val viewerUrls = normalizedVariants.mapNotNull {
        it.fullUrl ?: it.thumbUrl
    }.ifEmpty { fallbackUrls }
    val previewUrls = normalizedVariants.mapNotNull {
        it.thumbUrl ?: it.fullUrl
    }.ifEmpty { fallbackUrls }

    return ProfilePostItem(
        id = post.id,
        description = post.description,
        lqUrl = firstVariant?.lqUrl ?: fallbackUrls.firstOrNull(),
        previewUrl = firstVariant?.previewUrl ?: fallbackUrls.firstOrNull(),
        fullUrl = firstVariant?.fullUrl ?: fallbackUrls.firstOrNull(),
        viewerUrls = viewerUrls,
        previewUrls = previewUrls,
        imageVariants = normalizedVariants,
        likesCount = post.likesCount,
        commentsCount = post.commentsCount,
        commentersPreview = post.commentersPreview,
        category = post.category,
        createdAtMillis = post.createdAtMillis,
        optimisticState = post.optimisticState?.name,
        syncState = post.syncState,
        pendingMutationType = post.pendingMutationType,
        isOptimistic = post.isOptimistic,
        localPostId = post.localPostId,
        remotePostId = post.remotePostId,
        lastSyncError = post.lastSyncError,
    )
}

private fun countRemotePosts(posts: List<ProfilePost>): Int {
    return posts.count { post -> !post.isOptimistic || post.pendingMutationType != ProfilePostPendingMutationType.CREATE }
}
