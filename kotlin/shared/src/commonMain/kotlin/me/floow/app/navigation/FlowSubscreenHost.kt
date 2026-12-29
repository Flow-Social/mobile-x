package me.floow.app.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import me.floow.chatssearch.ui.SearchUsersStrings
import me.floow.chatssearch.ui.SharedSearchUsersRoute
import me.floow.chatssearch.uilogic.SearchUsersStateHolder
import me.floow.comments.CommentsRouteInitialData
import me.floow.comments.SharedCommentsRoute
import me.floow.comments.uilogic.CommentsStateHolder
import me.floow.shared.auth.AccountLogout
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.PostsRepository
import me.floow.domain.models.CommentId
import me.floow.domain.models.Post
import me.floow.shared.chats.model.ChatOpenMode
import me.floow.shared.chats.ui.ChatPlaybackTarget
import me.floow.shared.chats.ui.ForwardDestinationScreen
import me.floow.shared.chats.ui.prepareCommentForward
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.ui.SharedDirectChatRoute
import me.floow.shared.chats.ui.SharedRepliesRoute
import me.floow.shared.chats.uilogic.direct.DirectChatInitialRequest
import me.floow.shared.chats.uilogic.direct.DirectChatStateHolder
import me.floow.shared.chats.uilogic.replies.RepliesStateHolder
import me.floow.shared.main.ui.ProfileScreen
import me.floow.shared.profile.ui.settings.CommonThemePreference
import me.floow.shared.profile.ui.settings.PlatformThemeBridge
import me.floow.shared.profile.ui.settings.SettingsScreen
import me.floow.shared.profile.uilogic.ProfileHeaderSeed
import me.floow.shared.profile.uilogic.ProfileRepository
import me.floow.shared.profile.uilogic.ProfileStateHolder
import me.floow.uikit.components.media.transfer.PostMediaTransferStore
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import me.floow.uikit.util.LocalSwipeBackOverlayClose
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
internal fun SubscreenContent(
    subscreen: FlowSubscreen,
    isTopScreen: Boolean,
    onClose: () -> Unit,
    pushOverlay: (FlowSubscreen) -> Unit,
    onOpenChatProfile: (FlowSubscreen.Profile, ProfileHeaderFlight?) -> Unit,
    profileHeaderFlight: ProfileHeaderFlight?,
    replaceOverlay: (FlowSubscreen) -> Unit,
    postCacheById: MutableMap<String, Post>,
    overlayState: FlowOverlayState,
    defaultProfileStateHolder: ProfileStateHolder,
    onPresentFullscreenViewer: (HostedFullscreenImageViewer?) -> Unit,
    onOpenPlaybackMessage: (ChatPlaybackTarget) -> Unit,
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copyText: (String) -> Unit = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(it)) }
    val overlayClose = LocalSwipeBackOverlayClose.current
    val handleBack: () -> Unit = {
        if (overlayClose != null) overlayClose() else onClose()
    }

    when (subscreen) {
        is FlowSubscreen.Replies -> {
            val repliesStateHolder = koinInject<RepliesStateHolder>()
            SharedRepliesRoute(
                stateHolder = repliesStateHolder,
                onBackClick = handleBack,
                onOpenThread = { target ->
                    pushOverlay(FlowSubscreen.Comments(target.postId, target.commentId, target.replyToCommentId))
                },
                onOpenActorProfile = { target ->
                    pushOverlay(FlowSubscreen.Profile(userId = target.userId))
                },
                onShowMessage = {},
                modifier = Modifier.fillMaxSize(),
                isVisible = isTopScreen,
            )
        }

        is FlowSubscreen.DirectChat -> {
            val directChatStateHolder = koinInject<DirectChatStateHolder>()
            val isSaved = subscreen.isSavedMessages || subscreen.conversationId == 100L || subscreen.peerUserId == "saved" || subscreen.peerUserId == "self"
            val headerEndpoint = remember { if (isSaved) null else ProfileHeaderEndpoint() }
            ProfileHeaderScope(headerEndpoint) {
                SharedDirectChatRoute(
                    onForwardAuthorClick = { pushOverlay(FlowSubscreen.Profile(userId = it)) },
                    onCopyText = copyText,
                    onChooseForwardDestination = { pushOverlay(FlowSubscreen.ForwardDestination(it)) },
                    initialForwardDraft = subscreen.forwardDraft,
                    stateHolder = directChatStateHolder,
                    showVideoSurface = isTopScreen,
                    onOpenPlaybackMessage = onOpenPlaybackMessage,
                    initialRequest = DirectChatInitialRequest(
                        conversationId = subscreen.conversationId.takeIf { it > 0L },
                        anchorMessageId = subscreen.anchorMessageId,
                        openMode = if (subscreen.anchorMessageId != null) ChatOpenMode.FROM_MESSAGE_LINK else ChatOpenMode.FROM_LAST_SEEN,
                        peerUserId = subscreen.peerUserId,
                        peerDisplayName = subscreen.peerDisplayName.ifBlank { if (isSaved) "Избранное" else "Чат" },
                        peerAvatarUrl = subscreen.peerAvatarUrl,
                        isSavedMessages = isSaved,
                        allowCreateFromPeerUserId = subscreen.conversationId <= 0L && subscreen.peerUserId.isNotBlank() && !isSaved,
                    ),
                    onBackClick = handleBack,
                    onShowMessage = {},
                    onHeaderClick = { header, isOnline, lastSeenAtMillis ->
                        val peerUserId = header.peerUserId.ifBlank { subscreen.peerUserId }
                        if (isTopScreen && peerUserId.isNotBlank()) {
                            val seed = ProfileHeaderSeed(
                                userId = peerUserId,
                                displayName = header.title.takeIf { it.isNotBlank() },
                                username = null,
                                avatarUrl = header.avatarUrl,
                                avatarThumb = header.avatarThumb,
                                isOnline = isOnline,
                                lastSeenAtMillis = lastSeenAtMillis,
                            )
                            onOpenChatProfile(
                                FlowSubscreen.Profile(userId = peerUserId, headerSeed = seed),
                                headerEndpoint?.startFlight(),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        is FlowSubscreen.ForwardDestination -> {
            ForwardDestinationScreen(
                onBack = handleBack,
                onChoose = { target, conversationId ->
                    replaceOverlay(
                        FlowSubscreen.DirectChat(
                            conversationId = conversationId,
                            peerUserId = target.peerUserId.orEmpty(),
                            peerDisplayName = target.title,
                            peerAvatarUrl = target.avatarUrl,
                            isSavedMessages = target.visualType == ChatListItemVisualType.SavedMessages,
                            forwardDraft = subscreen.draft,
                        )
                    )
                },
            )
        }

        is FlowSubscreen.Profile -> {
            val profileRepository = koinInject<ProfileRepository>()
            subscreen.headerSeed?.let { seed ->
                profileRepository.putHeaderSeed(seed)
            }
            val profileStateHolder = if (subscreen.userId == "self" || subscreen.userId == "me") {
                defaultProfileStateHolder
            } else {
                koinInject<ProfileStateHolder> { parametersOf(subscreen.userId) }.also { holder ->
                    DisposableEffect(holder) { onDispose(holder::dispose) }
                }
            }
            ProfileHeaderScope(profileHeaderFlight?.target) {
                ProfileScreen(
                    stateHolder = profileStateHolder,
                    controlsStatusBar = isTopScreen,
                    onBackClick = handleBack,
                    onOpenPost = { postModel ->
                        overlayState.show(FlowOverlay.ViewPost(postModel))
                    },
                    onEditPost = { postItem ->
                        overlayState.show(FlowOverlay.EditPost(postItem))
                    },
                    onProfileEditClick = { data ->
                        overlayState.show(FlowOverlay.EditProfile(data))
                    },
                    onMessageButtonClick = { target ->
                        pushOverlay(
                            FlowSubscreen.DirectChat(
                                conversationId = 0L,
                                peerUserId = target.userId,
                                peerDisplayName = target.displayName,
                                peerAvatarUrl = target.avatarUrl,
                            )
                        )
                    },
                    onSettingsClick = {
                        pushOverlay(FlowSubscreen.Settings)
                    },
                    onBumpClick = { slug ->
                        overlayState.show(FlowOverlay.ProfileBump(slug))
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        is FlowSubscreen.Comments -> {
            val commentsStateHolder = koinInject<CommentsStateHolder>()
            val mediaTransferStore = koinInject<PostMediaTransferStore>()
            val postsRepository = koinInject<PostsRepository>()
            val cachedPost = remember(subscreen.postId) { postCacheById[subscreen.postId] }
            var initialCommentsData by remember(subscreen.postId) {
                mutableStateOf(
                    if (cachedPost != null) {
                        CommentsRouteInitialData(
                            postId = cachedPost.id,
                            postAuthorId = cachedPost.author.id,
                            postAuthorName = cachedPost.author.name?.value ?: cachedPost.author.username?.value ?: "Flow",
                            postAuthorAvatarUrl = cachedPost.author.avatarUrl,
                            postAuthorAvatarThumb = cachedPost.author.avatarThumb,
                            postAuthorUsername = cachedPost.author.username?.value,
                            postImageUrls = cachedPost.content.imageUrls,
                            postImageVariants = cachedPost.content.imageVariants,
                            postDescription = cachedPost.content.description,
                            postCreatedAt = cachedPost.createdAt,
                            postLikesCount = cachedPost.likesCount,
                            postIsSelf = false,
                            initialTargetCommentId = subscreen.targetCommentId?.toLongOrNull()?.let(::CommentId),
                        )
                    } else {
                        CommentsRouteInitialData(
                            postId = subscreen.postId,
                            postAuthorId = "",
                            postAuthorName = "Flow",
                            postAuthorAvatarUrl = null,
                            postAuthorUsername = null,
                            postImageUrls = emptyList(),
                            postImageVariants = emptyList(),
                            postDescription = null,
                            postCreatedAt = 0L,
                            postLikesCount = 0,
                            postIsSelf = false,
                            initialTargetCommentId = subscreen.targetCommentId?.toLongOrNull()?.let(::CommentId),
                        )
                    }
                )
            }

            LaunchedEffect(subscreen.postId) {
                when (val res = postsRepository.getPostById(subscreen.postId)) {
                    is GetDataResponse.Success<Post> -> {
                        val post = res.data
                        postCacheById[post.id] = post
                        initialCommentsData = CommentsRouteInitialData(
                            postId = post.id,
                            postAuthorId = post.author.id,
                            postAuthorName = post.author.name?.value ?: post.author.username?.value ?: "Flow",
                            postAuthorAvatarUrl = post.author.avatarUrl,
                            postAuthorAvatarThumb = post.author.avatarThumb,
                            postAuthorUsername = post.author.username?.value,
                            postImageUrls = post.content.imageUrls,
                            postImageVariants = post.content.imageVariants,
                            postDescription = post.content.description,
                            postCreatedAt = post.createdAt,
                            postLikesCount = post.likesCount,
                            postIsSelf = false,
                            initialTargetCommentId = subscreen.targetCommentId?.toLongOrNull()?.let(::CommentId),
                        )
                    }
                    else -> Unit
                }
            }

            SharedCommentsRoute(
                onCopyText = copyText,
                onForward = { ids ->
                    prepareCommentForward(ids)?.let { pushOverlay(FlowSubscreen.ForwardDestination(it)) }
                },
                initialData = initialCommentsData.copy(
                    fallbackTargetCommentId = subscreen.fallbackCommentId?.toLongOrNull()?.let(::CommentId),
                ),
                onBackClick = handleBack,
                onAuthorClick = { authorId ->
                    pushOverlay(FlowSubscreen.Profile(userId = authorId))
                },
                component = commentsStateHolder,
                mediaTransferStore = mediaTransferStore,
                commentsTitle = "Комментарии",
                commentsPhotoSubtitle = "Фото",
                onPresentFullscreenViewer = onPresentFullscreenViewer,
                modifier = Modifier.fillMaxSize(),
                isVisible = isTopScreen,
            )
        }

        is FlowSubscreen.PostDetail -> {
            FlowPostRoute(
                postId = subscreen.postId,
                presentation = subscreen.presentation,
                cachedPost = postCacheById[subscreen.postId],
                onBackClick = handleBack,
                onProfileClick = { authorId ->
                    pushOverlay(FlowSubscreen.Profile(userId = authorId))
                },
                onCommentsClick = { postId ->
                    pushOverlay(FlowSubscreen.Comments(postId = postId))
                },
                onEditPost = { postItem ->
                    overlayState.show(FlowOverlay.EditPost(postItem))
                },
                onDeletePost = handleBack,
                onPresentFullscreenViewer = onPresentFullscreenViewer,
                onPostCached = { post ->
                    postCacheById[post.id] = post
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        is FlowSubscreen.SearchUsers -> {
            val searchUsersStateHolder = koinInject<SearchUsersStateHolder>()
            DisposableEffect(searchUsersStateHolder) { onDispose(searchUsersStateHolder::dispose) }
            SharedSearchUsersRoute(
                onBackClick = handleBack,
                onUserPick = { userId ->
                    pushOverlay(FlowSubscreen.Profile(userId = userId))
                },
                component = searchUsersStateHolder,
                strings = SearchUsersStrings(
                    searchFieldPlaceholder = "Поиск по пользователям...",
                    recentSearchesTitle = "Недавние",
                    globalSearchTitle = "Глобальный поиск",
                    showMoreLabel = "Показать больше",
                    showLessLabel = "Скрыть",
                    messageSearchTitle = "Сообщения",
                    onlineLabel = "в сети",
                    offlineLabel = "не в сети",
                ),
                modifier = Modifier.fillMaxSize(),
            )
        }

        is FlowSubscreen.Settings -> {
            val logout = koinInject<AccountLogout>()
            val scope = rememberCoroutineScope()
            val themeMode by CommonThemePreference.mode.collectAsState()
            var iconMode by remember { mutableStateOf(PlatformThemeBridge.getIcon()) }

            SettingsScreen(
                currentTheme = themeMode,
                onThemeChange = {
                    CommonThemePreference.set(it)
                },
                currentIcon = iconMode,
                onIconChange = {
                    iconMode = it
                    PlatformThemeBridge.setIcon(it)
                },
                pushApi = koinInject<me.floow.domain.api.PushTokensApi>(),
                onLogout = {
                    scope.launch {
                        logout.logout()
                    }
                },
                onBackClick = handleBack,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
