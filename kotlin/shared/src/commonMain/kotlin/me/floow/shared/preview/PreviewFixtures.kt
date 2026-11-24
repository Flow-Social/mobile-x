package me.floow.shared.preview

import me.floow.domain.models.Post
import me.floow.domain.models.PostAuthor
import me.floow.domain.models.PostCategories
import me.floow.domain.models.PostContent
import me.floow.domain.models.PostImageVariant
import me.floow.domain.models.UserProfile
import me.floow.domain.values.ProfileName
import me.floow.domain.values.ProfileUsername
import me.floow.shared.chats.model.ChatDeliveryState
import me.floow.shared.chats.model.ChatDeliveryStatus
import me.floow.shared.chats.model.ChatListItemModel
import me.floow.shared.chats.model.ChatListItemVisualType
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel
import me.floow.shared.chats.model.ChatReplyDraft
import me.floow.shared.chats.model.ChatThreadHeaderModel
import me.floow.shared.chats.model.ConversationActivityState
import me.floow.shared.chats.model.RepliesThreadItemModel
import me.floow.shared.chats.uilogic.ChatsScreenState
import me.floow.shared.chats.uilogic.direct.DirectChatScreenState
import me.floow.shared.chats.uilogic.replies.RepliesScreenState
import me.floow.shared.profile.ui.addpost.CreatePostCategoryItem
import me.floow.shared.profile.ui.addpost.CreatePostGalleryImage
import me.floow.shared.profile.ui.addpost.CreatePostGalleryState
import me.floow.shared.profile.ui.addpost.CreatePostImageItem
import me.floow.shared.profile.ui.addpost.CreatePostUiState
import me.floow.shared.profile.ui.edit.EditProfileState
import me.floow.uikit.util.state.ValidatedField
import me.floow.shared.feed.uilogic.SharedFeedItem
import me.floow.shared.feed.uilogic.SharedFeedScreenState
import me.floow.shared.post.ui.PostScreenModel
import me.floow.shared.profile.uilogic.ProfileScreenState
import me.floow.shared.profile.ui.model.ProfilePostItem

object PreviewFixtures {

    // MARK: - Users & Profiles

    val mockProfilePosts = listOf(
        ProfilePostItem(
            id = "p1",
            description = "Первый тестовый пост для превью",
            viewerUrls = listOf("https://images.unsplash.com/photo-mock-1.jpg"),
            previewUrls = listOf("https://images.unsplash.com/photo-mock-1.jpg"),
            likesCount = 42,
            commentsCount = 7,
        ),
        ProfilePostItem(
            id = "p2",
            description = "Второй пост в сетке с красивой фотографией",
            viewerUrls = listOf("https://images.unsplash.com/photo-mock-2.jpg"),
            previewUrls = listOf("https://images.unsplash.com/photo-mock-2.jpg"),
            likesCount = 128,
            commentsCount = 14,
        ),
        ProfilePostItem(
            id = "p3",
            description = "Архитектура Flow V1 на KMP и Compose Multiplatform",
            viewerUrls = listOf("https://images.unsplash.com/photo-mock-3.jpg"),
            previewUrls = listOf("https://images.unsplash.com/photo-mock-3.jpg"),
            likesCount = 512,
            commentsCount = 33,
        ),
    )

    val mockProfileStateSuccess = ProfileScreenState.Success(
        id = "mock_user",
        shortUsername = "lerochka",
        avatarUri = "https://images.unsplash.com/avatar-lera.jpg",
        backgroundUri = "https://images.unsplash.com/bg-lera.jpg",
        displayName = "Лера",
        description = "СПбГИК 2 курс. Кодинг, СММ и чай.",
        totalLikesReceived = 1420,
        isSelf = true,
        isOnline = true,
        posts = mockProfilePosts,
        arePostsLoading = false,
        arePostsError = false,
        canLoadMorePosts = false,
        isLoadingMorePosts = false,
    )

    val mockProfileStateLoading = ProfileScreenState.Loading

    val mockProfileStateError = ProfileScreenState.Error("Не удалось загрузить профиль. Проверьте интернет.")

    val mockProfileStateEmpty = ProfileScreenState.Success(
        id = "mock_user_empty",
        shortUsername = "empty_user",
        avatarUri = null,
        backgroundUri = null,
        displayName = "Новый пользователь",
        description = null,
        totalLikesReceived = 0,
        isSelf = false,
        isOnline = false,
        posts = emptyList<ProfilePostItem>(),
        arePostsLoading = false,
        arePostsError = false,
        canLoadMorePosts = false,
        isLoadingMorePosts = false,
    )

    val mockProfileStateOtherUser = ProfileScreenState.Success(
        id = "user_bogdan",
        shortUsername = "bogdan",
        avatarUri = null,
        backgroundUri = null,
        displayName = "Богдан",
        description = "Flow Creator. KMP & Jetpack Compose.",
        totalLikesReceived = 9999,
        isSelf = false,
        isOnline = true,
        posts = mockProfilePosts.take(2),
        arePostsLoading = false,
        arePostsError = false,
        canLoadMorePosts = false,
        isLoadingMorePosts = false,
    )

    // MARK: - Chat Messages

    val mockChatMessages = listOf(
        ChatMessageItemModel(
            id = 1L,
            senderUserId = "user_bogdan",
            senderDisplayName = "Богдан",
            text = "Привет! Как там настройка Compose Multiplatform Preview?",
            createdAtMillis = 1711200000000L,
            isOutgoing = false,
            deliveryState = ChatDeliveryState.READ,
        ),
        ChatMessageItemModel(
            id = 2L,
            senderUserId = "mock_user",
            senderDisplayName = "Лера",
            text = "Привет! Всё отлично, вынесли expect/actual, сделали единый FlowPreview и покрываем UIKit компоненты.",
            createdAtMillis = 1711200060000L,
            isOutgoing = true,
            deliveryState = ChatDeliveryState.READ,
        ),
        ChatMessageItemModel(
            id = 3L,
            senderUserId = "user_bogdan",
            senderDisplayName = "Богдан",
            text = "Звучит супер! Заглушки на Coil картинки и LocalInspectionMode добавили?",
            createdAtMillis = 1711200120000L,
            isOutgoing = false,
            deliveryState = ChatDeliveryState.READ,
        ),
        ChatMessageItemModel(
            id = 4L,
            senderUserId = "mock_user",
            senderDisplayName = "Лера",
            text = "Да, ColorImage в обработчике и плейсхолдеры для нативных вьюх.",
            createdAtMillis = 1711200180000L,
            isOutgoing = true,
            replyToMessageId = 3L,
            replyToMessageText = "Звучит супер! Заглушки на Coil картинки и LocalInspectionMode добавили?",
            deliveryState = ChatDeliveryState.SENT,
        ),
        ChatMessageItemModel(
            id = 5L,
            senderUserId = "mock_user",
            senderDisplayName = "Лера",
            text = "Вот скриншот превьювера в действии",
            createdAtMillis = 1711200240000L,
            isOutgoing = true,
            deliveryState = ChatDeliveryState.READ,
            content = ChatMessageContent.Image(
                remoteUrl = "https://images.unsplash.com/photo-feed-1.jpg",
                width = 1080,
                height = 720,
            ),
        ),
        ChatMessageItemModel(
            id = 6L,
            senderUserId = "user_bogdan",
            senderDisplayName = "Богдан",
            text = "",
            createdAtMillis = 1711200300000L,
            isOutgoing = false,
            deliveryState = ChatDeliveryState.READ,
            content = ChatMessageContent.Voice(
                durationMs = 14_000L,
                waveform = listOf(15, 30, 55, 85, 60, 40, 75, 95, 65, 45, 25, 70, 90, 35, 20),
            ),
        ),
        ChatMessageItemModel(
            id = 7L,
            senderUserId = "mock_user",
            senderDisplayName = "Лера",
            text = "Слушаю! Сайдкар уже почти готов к проверке.",
            createdAtMillis = 1711200360000L,
            isOutgoing = true,
            replyToMessageId = 6L,
            replyToMessageText = "Голосовое сообщение",
            deliveryState = ChatDeliveryState.SENT,
        ),
    )

    // MARK: - Chat List Items

    val mockChatListItems = listOf(
        ChatListItemModel(
            id = "chat_1",
            peerUserId = "user_bogdan",
            conversationId = 101L,
            title = "Богдан",
            previewText = "Да, ColorImage в обработчике и плейсхолдеры для нативных вьюх.",
            timeLabel = "14:32",
            unreadCount = 0,
            isMuted = false,
            isOnline = true,
            avatarUrl = "https://images.unsplash.com/avatar-bogdan.jpg",
            isOutgoingPreview = true,
            deliveryStatus = ChatDeliveryStatus.Sent,
            visualType = ChatListItemVisualType.Regular,
            isPinned = true,
        ),
        ChatListItemModel(
            id = "chat_2",
            peerUserId = "user_alisa",
            conversationId = 102L,
            title = "Алиса",
            previewText = "Скинула макеты в Figma, посмотри когда будет время",
            timeLabel = "12:15",
            unreadCount = 3,
            isMuted = false,
            isOnline = false,
            avatarUrl = "https://images.unsplash.com/avatar-alisa.jpg",
            isOutgoingPreview = false,
            deliveryStatus = null,
            visualType = ChatListItemVisualType.Regular,
            isPinned = false,
        ),
        ChatListItemModel(
            id = "chat_saved",
            peerUserId = null,
            conversationId = 100L,
            title = "Избранное",
            previewText = "Заметка: проверить сборку под iOS Simulator",
            timeLabel = "Вчера",
            unreadCount = 0,
            isMuted = true,
            isOnline = false,
            avatarUrl = null,
            isOutgoingPreview = false,
            deliveryStatus = null,
            visualType = ChatListItemVisualType.SavedMessages,
            isPinned = false,
        ),
        ChatListItemModel(
            id = "chat_3",
            peerUserId = "user_dima",
            conversationId = 103L,
            title = "Дима",
            previewText = "печатает...",
            timeLabel = "10:04",
            unreadCount = 0,
            isMuted = true,
            isOnline = true,
            avatarUrl = "https://images.unsplash.com/avatar-dima.jpg",
            isOutgoingPreview = false,
            deliveryStatus = null,
            visualType = ChatListItemVisualType.Regular,
            activityState = ConversationActivityState.Typing(displayName = "Дима", expiresAtMillis = 1711200200000L),
            isPinned = false,
        ),
    )

    // MARK: - Chats Screen States

    val mockChatsStateHasData = ChatsScreenState.HasData(
        chats = mockChatListItems,
        isLoadingMore = false,
        hasMore = false,
        loadMoreError = false,
    )

    val mockChatsStateNoChats = ChatsScreenState.NoChats

    val mockChatsStateLoading = ChatsScreenState.Loading

    val mockChatsStateError = ChatsScreenState.Error

    // MARK: - Direct Chat Screen States

    val mockDirectChatHeader = ChatThreadHeaderModel(
        peerUserId = "user_bogdan",
        selfUserId = "mock_user",
        title = "Богдан",
        avatarUrl = "https://images.unsplash.com/avatar-bogdan.jpg",
        subtitle = "был(а) недавно",
        isSavedMessages = false,
    )

    val mockDirectChatStateHasData = DirectChatScreenState.HasData(
        conversationId = 101L,
        header = mockDirectChatHeader,
        messages = mockChatMessages,
        input = "Да, сайдкар всё отрендерит в 0!",
        replyDraft = ChatReplyDraft(
            messageId = 3L,
            author = "Богдан",
            preview = "Звучит супер! Заглушки на Coil картинки и LocalInspectionMode добавили?",
        ),
        peerIsOnline = true,
        showUnreadIndicators = true,
    )

    val mockDirectChatStateNoMessages = DirectChatScreenState.NoMessages(
        conversationId = 102L,
        header = mockDirectChatHeader.copy(
            title = "Алиса",
            avatarUrl = "https://images.unsplash.com/avatar-alisa.jpg",
            subtitle = "была 15 минут назад",
        ),
        input = "",
        peerIsOnline = false,
    )

    val mockDirectChatStateLoading = DirectChatScreenState.Loading

    val mockDirectChatStateError = DirectChatScreenState.Error("Не удалось загрузить сообщения")

    // MARK: - Feed Posts & Screen States

    val mockFeedPosts = listOf(
        Post(
            id = "feed_post_1",
            author = PostAuthor(
                id = "author_lera",
                name = ProfileName.create("Лера"),
                username = ProfileUsername.create("lerochka"),
                avatarUrl = "https://images.unsplash.com/avatar-lera.jpg",
            ),
            content = PostContent(
                imageUrls = listOf("https://images.unsplash.com/photo-feed-1.jpg"),
                description = "Запустили превью на Compose Multiplatform! Работает плавно и без задержек.",
                imageVariants = listOf(
                    PostImageVariant(
                        fullUrl = "https://images.unsplash.com/photo-feed-1.jpg",
                        thumbUrl = "https://images.unsplash.com/photo-feed-1.jpg",
                        width = 1080,
                        height = 1350,
                    )
                ),
            ),
            category = PostCategories.TECH,
            createdAt = 1711200000000L,
            likesCount = 342,
            commentsCount = 28,
        ),
        Post(
            id = "feed_post_2",
            author = PostAuthor(
                id = "author_bogdan",
                name = ProfileName.create("Богдан"),
                username = ProfileUsername.create("bogdan"),
                avatarUrl = "https://images.unsplash.com/avatar-bogdan.jpg",
            ),
            content = PostContent(
                imageUrls = listOf("https://images.unsplash.com/photo-feed-2.jpg"),
                description = "Новый дизайн карточек ленты Flow V1. Свайпайте вправо для лайка!",
                imageVariants = listOf(
                    PostImageVariant(
                        fullUrl = "https://images.unsplash.com/photo-feed-2.jpg",
                        thumbUrl = "https://images.unsplash.com/photo-feed-2.jpg",
                        width = 1080,
                        height = 1350,
                    )
                ),
            ),
            category = PostCategories.LIFESTYLE,
            createdAt = 1711200100000L,
            likesCount = 512,
            commentsCount = 47,
        ),
    )

    val mockFeedItems = listOf(
        SharedFeedItem(
            entryId = 1001L,
            post = mockFeedPosts[0],
            recommendationReason = "Рекомендовано вам",
        ),
        SharedFeedItem(
            entryId = 1002L,
            post = mockFeedPosts[1],
            recommendationReason = "Популярное в технологиях",
        ),
    )

    val mockFeedStateSuccess = SharedFeedScreenState.Success(
        feedItems = mockFeedItems,
        userProfile = UserProfile(),
        recommendationReason = "Рекомендовано вам",
        lastSwipeInfo = null,
        lastAnalysisResult = null,
        canUndo = true,
        isLoadingNext = false,
        isRecordingSwipe = false,
        noMoreForNow = false,
    )

    val mockFeedStateNoMorePosts = SharedFeedScreenState.NoMorePosts

    val mockFeedStateLoading = SharedFeedScreenState.Loading

    val mockFeedStateError = SharedFeedScreenState.Error

    // MARK: - Post Screen Model

    val mockPostScreenModel = PostScreenModel(
        postId = "post_preview_1",
        imageUrls = listOf(
            "https://images.unsplash.com/photo-feed-1.jpg",
            "https://images.unsplash.com/photo-feed-2.jpg",
        ),
        imageVariants = emptyList(),
        description = "Новый релиз Flow V1. Полноэкранный просмотр карточек, поддержка жестов и плавная навигация.",
        authorId = "author_lera",
        authorName = "Лера",
        authorUsername = "lerochka",
        authorAvatarUrl = "https://images.unsplash.com/avatar-lera.jpg",
        category = "TECH",
        createdAtLabel = "14:30",
        topBarCreatedAtLabel = "Сегодня в 14:30",
        descriptionTimeLabel = "14:30",
        likesCount = 256,
        commentsCount = 18,
        commentersPreview = listOf("user_bogdan", "user_alisa"),
        isSelf = false,
    )

    // MARK: - Replies Screen States

    val mockRepliesItems = listOf(
        RepliesThreadItemModel(
            messageId = 101L,
            actorUserId = "user_bogdan",
            actorDisplayName = "Богдан",
            actorAvatarUrl = "https://images.unsplash.com/avatar-bogdan.jpg",
            text = "Отличная работа с превьюхами!",
            createdAtMillis = 1711200000000L,
            targetPostId = "post_preview_1",
            isUnread = true,
        ),
        RepliesThreadItemModel(
            messageId = 102L,
            actorUserId = "user_alisa",
            actorDisplayName = "Алиса",
            actorAvatarUrl = "https://images.unsplash.com/avatar-alisa.jpg",
            text = "Макеты в Figma тоже обновила, сверься.",
            createdAtMillis = 1711200060000L,
            targetPostId = "post_preview_1",
            isUnread = false,
        ),
    )

    val mockRepliesStateHasData = RepliesScreenState.HasData(
        items = mockRepliesItems,
        unreadCount = 1,
    )

    val mockRepliesStateEmpty = RepliesScreenState.Empty

    val mockRepliesStateLoading = RepliesScreenState.Loading

    val mockRepliesStateError = RepliesScreenState.Error("Не удалось загрузить ответы")

    // MARK: - Create / Edit Post

    val mockCreatePostCategories = listOf(
        CreatePostCategoryItem(code = "art", title = "Арт"),
        CreatePostCategoryItem(code = "dev", title = "Разработка"),
        CreatePostCategoryItem(code = "photo", title = "Фотография"),
    )

    val mockCreatePostImages = listOf(
        CreatePostImageItem(id = "img_1", uri = "https://images.unsplash.com/photo-1517841905240-472988babdf9?w=600"),
        CreatePostImageItem(id = "img_2", uri = "https://images.unsplash.com/photo-1534528741775-53994a69daeb?w=600"),
    )

    val mockCreatePostUiState = CreatePostUiState(
        description = "Делюсь первыми кадрами из новой поездки! Как вам свет?",
        selectedImages = mockCreatePostImages,
        categories = mockCreatePostCategories,
        selectedCategoryCode = "photo",
        isCategoriesLoading = false,
        isCategoriesError = false,
        isPublishing = false,
        publishingStage = null,
        uploadProgress = 0,
        uploadTotal = 0,
        errorMessage = null,
        canPublish = true,
    )

    val mockEditPostUiState = CreatePostUiState(
        description = "Обновленный текст поста с описанием новой версии проекта.",
        selectedImages = mockCreatePostImages,
        categories = emptyList(),
        selectedCategoryCode = null,
        isCategoriesLoading = false,
        isCategoriesError = false,
        isPublishing = false,
        publishingStage = null,
        uploadProgress = 0,
        uploadTotal = 0,
        errorMessage = null,
        canPublish = true,
    )

    // MARK: - Edit Profile

    val mockEditProfileState = EditProfileState.Edit(
        name = ValidatedField.Valid("Богдан"),
        username = ValidatedField.Valid("bogdan"),
        bio = ValidatedField.Valid("Flow Kotlin Multiplatform developer. Coffee and code."),
        avatarRemoteUrl = "https://images.unsplash.com/photo-1534528741775-53994a69daeb?w=400",
        backgroundRemoteUrl = "https://images.unsplash.com/photo-1517841905240-472988babdf9?w=800",
        isSubmitting = false,
    )

    // MARK: - Gallery Picker

    val mockGalleryImages = List(9) { index ->
        CreatePostGalleryImage(
            uri = "https://images.unsplash.com/photo-mock-${index + 1}.jpg",
            displayName = "IMG_${1000 + index}.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1024L * (500 + index * 120),
        )
    }

    val mockGalleryState = CreatePostGalleryState(
        images = mockGalleryImages,
        isLoading = false,
        hasPermission = true,
        requestPermission = {},
    )
}
