package me.floow.shared.post.ui

import me.floow.shared.preview.PreviewFixtures
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview
import me.floow.uikit.theme.FlowIconSize

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.share_icon
import kotlinx.coroutines.launch
import me.floow.uikit.components.media.transfer.PainterRef
import me.floow.uikit.components.media.transfer.PostMediaSourceOwner
import me.floow.uikit.components.media.transfer.PostMediaSourceSnapshot
import me.floow.uikit.components.media.viewer2.FullscreenImageViewer
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerAction
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerModel
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import me.floow.uikit.components.media.viewer2.SharedImageOrigin
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.reduce
import me.floow.uikit.components.media.viewer2.rememberFullscreenImageViewerState
import me.floow.uikit.components.media.viewer2.viewerSourceRevealProgress
import me.floow.uikit.components.topbar.ModalSheetTopBar
import org.jetbrains.compose.resources.painterResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostScreen(
    model: PostScreenModel,
    onBackClick: () -> Unit,
    onProfileClick: (String) -> Unit,
    onCommentsClick: (PostMediaSourceSnapshot?) -> Unit,
    onShareClick: () -> Unit,
    onEditPost: (PostMediaSourceSnapshot?) -> Unit,
    onDeletePost: () -> Unit,
    onProfileTagClick: (String) -> Unit = {},
    onPostLinkClick: (String, String) -> Unit = { _, _ -> },
    onPresentFullscreenViewer: ((HostedFullscreenImageViewer?) -> Unit)? = null,
    onProfileModalScrollAtTopChanged: (Boolean) -> Unit = {},
    presentation: PostScreenPresentation = PostScreenPresentation.FullscreenLegacy,
    topBarModifier: Modifier = Modifier,
    modifier: Modifier = Modifier
) {
    val cleanedImageUrls = remember(model.imageUrls) { model.imageUrls.map(String::trim).filter(String::isNotEmpty) }
    val handoffSnapshot = remember(model.mediaTransferSnapshot, model.postId) {
        model.mediaTransferSnapshot?.takeIf { it.postId == model.postId }
    }
    val previewUrls = remember(cleanedImageUrls, handoffSnapshot) {
        val snapshotPreviewUrls = handoffSnapshot
            ?.previewUrls
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()
        if (snapshotPreviewUrls.size == cleanedImageUrls.size) snapshotPreviewUrls
        else cleanedImageUrls.map { toDetailVariantUrls(it).previewUrl }
    }
    val initialPage = remember(cleanedImageUrls, handoffSnapshot) {
        if (cleanedImageUrls.isEmpty()) 0
        else handoffSnapshot?.selectedIndex?.coerceIn(0, cleanedImageUrls.lastIndex) ?: 0
    }
    val galleryPagerState = rememberPagerState(
        initialPage = initialPage,
        pageCount = { cleanedImageUrls.size }
    )
    var profileModalSelectedIndex by remember(model.postId, initialPage) {
        mutableStateOf(initialPage)
    }
    val profileModalListState = rememberLazyListState()
    val viewerState = rememberFullscreenImageViewerState()
    val coroutineScope = rememberCoroutineScope()
    val hapticFeedback = LocalHapticFeedback.current
    val pagerZoneKey = remember { "shared_post_gallery_pager_zone" }
    val liveOrigins = remember(model.postId, cleanedImageUrls) { mutableStateMapOf<Int, SharedImageOrigin>() }
    val sourcePainters = remember(model.postId, cleanedImageUrls) { mutableStateMapOf<Int, Painter>() }
    val aspectRatioForPage: (Int) -> Float? = { page ->
        model.imageVariants.getOrNull(page)?.aspectRatioOrNull()
            ?: sourcePainters[page]?.let(::resolvePainterAspectRatioOrNull)
            ?: handoffSnapshot?.paintersByIndex?.get(page)?.painter?.let(::resolvePainterAspectRatioOrNull)
            ?: liveOrigins[page]?.aspectRatio
    }
    var hiddenSourceKey by remember(model.postId) { mutableStateOf<String?>(null) }
    var pendingClosePage by remember(model.postId) { mutableStateOf<Int?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showProfileActionsMenu by remember { mutableStateOf(false) }
    var viewerOpeningPainter by remember(model.postId) { mutableStateOf<Painter?>(null) }
    val viewerModelProvider = {
        FullscreenImageViewerModel(
            images = cleanedImageUrls,
            title = model.authorName ?: "@${model.authorUsername ?: "unknown"}",
            subtitleProvider = { listOfNotNull("Фото", model.createdAtLabel).joinToString(" • ") },
            openingPainter = if (viewerState.phase == me.floow.uikit.components.media.viewer2.ViewerPhase.Opening) {
                viewerOpeningPainter
                    ?: sourcePainters[viewerState.page]
                    ?: handoffSnapshot?.paintersByIndex?.get(viewerState.page)?.painter
            } else {
                null
            },
            originForPage = { page ->
                liveOrigins[page] ?: liveOrigins.values.firstOrNull()?.let { sample ->
                    sample.rectInWindow.toPostGalleryOrigin(
                        sourceKey = viewerSourceKeyForPage(presentation, model.postId, page),
                        imageAspectRatio = aspectRatioForPage(page),
                        cornerRadiusPx = sample.cornerRadiusPx,
                        sourceScaleMode = sample.sourceScaleMode,
                    )
                }
            },
            aspectRatioForPage = aspectRatioForPage,
        )
    }
    val hostedViewer = remember(viewerState, onPresentFullscreenViewer) {
        HostedFullscreenImageViewer(
            modelProvider = viewerModelProvider,
            state = viewerState,
            onAction = { action ->
                when (action) {
                    is FullscreenImageViewerAction.RequestClose -> {
                        val viewerModel = viewerModelProvider()
                        val closePage = action.page?.coerceIn(0, (viewerModel.images.size - 1).coerceAtLeast(0))
                        pendingClosePage = closePage
                        closePage?.let { page ->
                            if (presentation == PostScreenPresentation.ProfileModal) {
                                profileModalSelectedIndex = page
                            } else if (galleryPagerState.currentPage != page) {
                                coroutineScope.launch { galleryPagerState.scrollToPage(page) }
                            }
                        }
                        val resolvedOrigin = action.origin
                            ?: closePage?.let { page ->
                                liveOrigins[page] ?: liveOrigins.values.firstOrNull()?.let { sample ->
                                    sample.rectInWindow.toPostGalleryOrigin(
                                        sourceKey = viewerSourceKeyForPage(presentation, model.postId, page),
                                        imageAspectRatio = aspectRatioForPage(page),
                                        cornerRadiusPx = sample.cornerRadiusPx,
                                        sourceScaleMode = sample.sourceScaleMode,
                                    )
                                }
                            }
                        hiddenSourceKey = resolvedOrigin?.sourceKey
                            ?: closePage?.let { viewerSourceKeyForPage(presentation, model.postId, it) }
                            ?: hiddenSourceKey
                        viewerState.reduce(
                            action.copy(page = closePage ?: action.page ?: 0, origin = resolvedOrigin),
                            viewerModel.images.size,
                        )
                    }
                    FullscreenImageViewerAction.CloseAnimationFinished -> {
                        val viewerModel = viewerModelProvider()
                        viewerState.reduce(action, viewerModel.images.size)
                        pendingClosePage = null
                        hiddenSourceKey = null
                        viewerOpeningPainter = null
                        onPresentFullscreenViewer?.invoke(null)
                    }
                    is FullscreenImageViewerAction.Open -> {
                        val viewerModel = viewerModelProvider()
                        hiddenSourceKey = action.origin?.sourceKey
                            ?: viewerSourceKeyForPage(presentation, model.postId, action.page)
                        pendingClosePage = null
                        viewerState.reduce(action, viewerModel.images.size)
                    }
                    is FullscreenImageViewerAction.PageChanged -> {
                        val page = action.page.coerceIn(0, (viewerModelProvider().images.size - 1).coerceAtLeast(0))
                        if (presentation == PostScreenPresentation.ProfileModal) {
                            profileModalSelectedIndex = page
                        } else if (galleryPagerState.currentPage != page) {
                            coroutineScope.launch { galleryPagerState.scrollToPage(page) }
                        }
                        hiddenSourceKey = liveOrigins[page]?.sourceKey
                            ?: viewerSourceKeyForPage(presentation, model.postId, page)
                        viewerState.reduce(action, viewerModelProvider().images.size)
                    }
                    else -> viewerState.reduce(action, viewerModelProvider().images.size)
                }
            }
        )
    }

    val currentMediaSnapshot by remember(
        model.postId,
        cleanedImageUrls,
        previewUrls,
        galleryPagerState,
        presentation,
        profileModalSelectedIndex
    ) {
        derivedStateOf {
            if (cleanedImageUrls.isEmpty()) return@derivedStateOf null
            val selectedIndex = when (presentation) {
                PostScreenPresentation.ProfileModal -> profileModalSelectedIndex.coerceIn(0, cleanedImageUrls.lastIndex)
                PostScreenPresentation.FullscreenLegacy -> galleryPagerState.currentPage.coerceIn(0, cleanedImageUrls.lastIndex)
            }
            PostMediaSourceSnapshot(
                postId = model.postId,
                owner = PostMediaSourceOwner.POST,
                selectedIndex = selectedIndex,
                urls = cleanedImageUrls,
                previewUrls = previewUrls,
                paintersByIndex = sourcePainters.mapValues { (_, painter) -> PainterRef(painter) },
                boundsByIndex = liveOrigins.mapValues { (_, origin) -> origin.rectInWindow },
            )
        }
    }

    DisposableEffect(onPresentFullscreenViewer) {
        onDispose { onPresentFullscreenViewer?.invoke(null) }
    }

    LaunchedEffect(presentation, profileModalListState) {
        if (presentation == PostScreenPresentation.ProfileModal) {
            snapshotFlow {
                profileModalListState.firstVisibleItemIndex == 0 && profileModalListState.firstVisibleItemScrollOffset == 0
            }.collect { isAtTop ->
                onProfileModalScrollAtTopChanged(isAtTop)
            }
        } else {
            onProfileModalScrollAtTopChanged(true)
        }
    }
    LaunchedEffect(viewerState.phase) {
        if (viewerState.phase == ViewerPhase.Closed) {
            hiddenSourceKey = null
            pendingClosePage = null
            viewerOpeningPainter = null
        }
    }
    val hiddenSourceRevealProgress = viewerSourceRevealProgress(
        phase = viewerState.phase,
        transitionProgress = viewerState.transitionProgress,
    )

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Удалить пост?") },
            text = { Text("Это действие нельзя отменить") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        onDeletePost()
                    }
                ) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (presentation == PostScreenPresentation.ProfileModal) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 8.dp)
            ) {
                ModalSheetTopBar(
                    onCloseClick = onBackClick,
                    modifier = topBarModifier,
                    titleText = buildAnnotatedString {
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Medium)) {
                            append("@${model.authorUsername ?: "unknown"}")
                        }
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)) {
                            append(" / ${model.topBarCreatedAtLabel ?: model.createdAtLabel ?: ""}")
                        }
                    },
                    action = {
                        Box {
                            OutlinedButton(
                                onClick = { showProfileActionsMenu = !showProfileActionsMenu },
                                modifier = Modifier.size(width = 54.dp, height = 32.dp),
                                shape = RoundedCornerShape(100.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
                            ) {
                                Icon(
                                    imageVector = me.floow.assetboard.shared.AssetIconsFilledMoreHoriz,
                                    contentDescription = "Действия",
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(FlowIconSize.Compact)
                                )
                            }
                            DropdownMenu(
                                expanded = showProfileActionsMenu,
                                onDismissRequest = { showProfileActionsMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Поделиться") },
                                    onClick = {
                                        showProfileActionsMenu = false
                                        onShareClick()
                                    }
                                )
                                if (model.isSelf) {
                                    DropdownMenuItem(
                                        text = { Text("Редактировать") },
                                        onClick = {
                                            showProfileActionsMenu = false
                                            onEditPost(currentMediaSnapshot)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Удалить") },
                                        onClick = {
                                            showProfileActionsMenu = false
                                            showDeleteDialog = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                )

                LazyColumn(
                    state = profileModalListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(0.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    item("profile_modal_gallery") {
                        if (cleanedImageUrls.isNotEmpty()) {
                            ProfileModalHeroCarousel(
                                imageUrls = cleanedImageUrls,
                                imageVariants = model.imageVariants,
                                initialIndex = initialPage,
                                selectedIndex = profileModalSelectedIndex,
                                onSelectedIndexChange = { profileModalSelectedIndex = it },
                                postId = model.postId,
                                initialPainters = handoffSnapshot?.paintersByIndex?.mapValues { it.value.painter },
                                onOriginChanged = { index, origin ->
                                    if (origin == null) liveOrigins.remove(index) else liveOrigins[index] = origin
                                },
                                onPainterReady = { index, painter ->
                                    sourcePainters[index] = painter
                                },
                                onImageClick = { index, painter ->
                                    if (viewerState.visible) return@ProfileModalHeroCarousel
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewerOpeningPainter = painter
                                        ?: sourcePainters[index]
                                        ?: handoffSnapshot?.paintersByIndex?.get(index)?.painter
                                    hiddenSourceKey = liveOrigins[index]?.sourceKey
                                    onPresentFullscreenViewer?.invoke(hostedViewer)
                                    hostedViewer.onAction(
                                        FullscreenImageViewerAction.Open(
                                            page = index,
                                            origin = liveOrigins[index],
                                        )
                                    )
                                },
                                hiddenSourceKey = hiddenSourceKey,
                                hiddenSourceRevealProgress = hiddenSourceRevealProgress,
                            )
                        }
                    }
                    item("profile_modal_content") {
                        ProfileModalFeedTextContent(
                            description = model.description,
                            timeLabel = model.descriptionTimeLabel ?: model.createdAtLabel.orEmpty(),
                            linkColor = categoryColor(model.category.orEmpty()),
                            onProfileTagClick = onProfileTagClick,
                            onPostLinkClick = onPostLinkClick,
                            onCommentsClick = { onCommentsClick(currentMediaSnapshot) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 4.dp,
                                    top = 16.dp,
                                    end = 4.dp,
                                    bottom = 6.dp,
                                )
                        )
                    }
                }
                ProfileModalFeedPostFooter(
                    commentsCount = model.commentsCount,
                    commentersPreview = model.commentersPreview,
                    onCommentsClick = { onCommentsClick(currentMediaSnapshot) }
                )
            }
        } else {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                topBar = {
                    TopAppBar(
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "@${model.authorUsername ?: "unknown"}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.clickable(enabled = model.authorId.isNotBlank()) {
                                        onProfileClick(model.authorId)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                if (!model.category.isNullOrBlank()) {
                                    Surface(
                                        color = categoryColor(model.category),
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text(
                                            text = toDisplayTag(model.category),
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onBackClick) {
                                Icon(
                                    imageVector = me.floow.assetboard.shared.AssetIconsAutoMirroredFilledArrowBack,
                                    contentDescription = "Назад",
                        modifier = Modifier.size(FlowIconSize.Default)
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = onShareClick) {
                                Icon(
                                    painter = painterResource(Res.drawable.share_icon),
                                    contentDescription = "Поделиться"
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                },
                bottomBar = {
                    PostCommentsFooter(
                        commentsCount = model.commentsCount,
                        commentersPreview = model.commentersPreview,
                        onCommentsClick = { onCommentsClick(currentMediaSnapshot) }
                    )
                },
                contentWindowInsets = WindowInsets(0)
            ) { innerPadding ->
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(innerPadding)
                ) {
                    item(key = "gallery") {
                        if (cleanedImageUrls.isNotEmpty()) {
                            PostImageGallery(
                                imageUrls = cleanedImageUrls,
                                imageVariants = model.imageVariants,
                                initialPainters = handoffSnapshot?.paintersByIndex?.mapValues { it.value.painter },
                                pagerState = galleryPagerState,
                                hapticFeedback = hapticFeedback,
                                pagerZoneKey = pagerZoneKey,
                                postId = model.postId,
                                onOriginChanged = { index, origin ->
                                    if (origin == null) liveOrigins.remove(index) else liveOrigins[index] = origin
                                },
                                onPainterReady = { index, painter ->
                                    sourcePainters[index] = painter
                                },
                                aspectRatioForPage = aspectRatioForPage,
                                onImageClick = { index, painter ->
                                    if (viewerState.visible) return@PostImageGallery
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewerOpeningPainter = painter
                                        ?: sourcePainters[index]
                                        ?: handoffSnapshot?.paintersByIndex?.get(index)?.painter
                                    hiddenSourceKey = liveOrigins[index]?.sourceKey
                                    onPresentFullscreenViewer?.invoke(hostedViewer)
                                    hostedViewer.onAction(
                                        FullscreenImageViewerAction.Open(
                                            page = index,
                                            origin = liveOrigins[index],
                                        )
                                    )
                                },
                                hiddenSourceKey = hiddenSourceKey,
                                hiddenSourceRevealProgress = hiddenSourceRevealProgress,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (model.isSelf) {
                        item(key = "actions") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onEditPost(currentMediaSnapshot) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Редактировать")
                                }
                                TextButton(
                                    onClick = { showDeleteDialog = true },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }

                    item(key = "description") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (!model.description.isNullOrBlank()) {
                                SharedLinkifiedText(
                                    text = model.description,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onBackground
                                    ),
                                    linkColor = categoryColor(model.category.orEmpty()),
                                    onProfileTagClick = onProfileTagClick,
                                    onPostLinkClick = onPostLinkClick
                                )
                            } else {
                                Text(
                                    text = "Без описания",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = me.floow.assetboard.shared.AssetIconsFilledFavorite,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(FlowIconSize.Compact)
                                )
                                Text(
                                    text = model.likesCount.toString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                            }

                            if (!model.createdAtLabel.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Text(
                                        text = model.createdAtLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (onPresentFullscreenViewer == null) {
            FullscreenImageViewer(
                model = viewerModelProvider(),
                state = viewerState,
                onAction = hostedViewer.onAction,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun PostContent(
    model: PostScreenModel,
    modifier: Modifier = Modifier,
    presentation: PostScreenPresentation = PostScreenPresentation.FullscreenLegacy,
    onBackClick: () -> Unit = {},
    onProfileClick: (String) -> Unit = {},
    onCommentsClick: (PostMediaSourceSnapshot?) -> Unit = {},
    onShareClick: () -> Unit = {},
    onEditPost: (PostMediaSourceSnapshot?) -> Unit = {},
    onDeletePost: () -> Unit = {},
    onProfileTagClick: (String) -> Unit = {},
    onPostLinkClick: (String, String) -> Unit = { _, _ -> },
    onPresentFullscreenViewer: ((HostedFullscreenImageViewer?) -> Unit)? = null,
    onProfileModalScrollAtTopChanged: (Boolean) -> Unit = {},
    topBarModifier: Modifier = Modifier,
) {
    PostScreen(
        model = model,
        onBackClick = onBackClick,
        onProfileClick = onProfileClick,
        onCommentsClick = onCommentsClick,
        onShareClick = onShareClick,
        onEditPost = onEditPost,
        onDeletePost = onDeletePost,
        onProfileTagClick = onProfileTagClick,
        onPostLinkClick = onPostLinkClick,
        onPresentFullscreenViewer = onPresentFullscreenViewer,
        onProfileModalScrollAtTopChanged = onProfileModalScrollAtTopChanged,
        presentation = presentation,
        topBarModifier = topBarModifier,
        modifier = modifier,
    )
}

@Preview
@Composable
private fun PostScreenFullscreenPreview() {
    FlowPreview(darkTheme = false) {
        PostContent(
            model = PreviewFixtures.mockPostScreenModel,
            presentation = PostScreenPresentation.FullscreenLegacy,
        )
    }
}

@Preview
@Composable
private fun PostScreenFullscreenDarkPreview() {
    FlowPreview(darkTheme = true) {
        PostContent(
            model = PreviewFixtures.mockPostScreenModel,
            presentation = PostScreenPresentation.FullscreenLegacy,
        )
    }
}

@Preview
@Composable
private fun PostScreenProfileModalPreview() {
    FlowPreview(darkTheme = false) {
        PostContent(
            model = PreviewFixtures.mockPostScreenModel,
            presentation = PostScreenPresentation.ProfileModal,
        )
    }
}

@Preview
@Composable
private fun PostScreenProfileModalDarkPreview() {
    FlowPreview(darkTheme = true) {
        PostContent(
            model = PreviewFixtures.mockPostScreenModel,
            presentation = PostScreenPresentation.ProfileModal,
        )
    }
}
