package me.floow.app.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import me.floow.domain.auth.AuthTokenState
import me.floow.domain.auth.TokenStorage
import me.floow.domain.models.Post
import me.floow.shared.chats.ui.ChatPlaybackTarget
import me.floow.shared.chats.ui.FloatingChatVideo
import me.floow.shared.chats.ui.LocalChatPlayback
import me.floow.shared.chats.ui.SharedChatPlaybackBar
import me.floow.shared.chats.ui.rememberChatPlaybackSession
import me.floow.shared.login.ui.createprofile.CreateProfileScreen
import me.floow.shared.login.ui.login.LoginScreen
import me.floow.shared.login.uilogic.LoginState
import me.floow.shared.login.uilogic.LoginViewModel
import me.floow.shared.login.uilogic.createprofile.CreateProfileStateHolder
import me.floow.shared.profile.uilogic.ProfileScreenState
import me.floow.shared.profile.uilogic.ProfileStateHolder
import me.floow.shared.profile.uilogic.edit.EditProfileOverlayData
import me.floow.shared.profile.uilogic.toActionContext
import me.floow.shared.profile.uilogic.toEditProfileOverlayData
import me.floow.uikit.components.media.viewer2.FullscreenImageViewer
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.calculateViewerBackgroundCornerRadius
import me.floow.uikit.components.media.viewer2.calculateViewerBackgroundScale
import me.floow.uikit.util.SwipeBackOverlay
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
fun FlowRootNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
) {
    val chatPlayback = rememberChatPlaybackSession()
    CompositionLocalProvider(LocalChatPlayback provides chatPlayback) {
        FlowRootNavigation(navController, modifier)
    }
}

@Composable
private fun FlowRootNavigation(
    navController: NavHostController,
    modifier: Modifier,
) {
    val overlayState = rememberFlowOverlayState()
    val density = LocalDensity.current
    val tokenStorage = koinInject<TokenStorage>()
    val authState by tokenStorage.authState.collectAsState()
    val chatPlayback = LocalChatPlayback.current
    LaunchedEffect(authState is AuthTokenState.Authenticated) {
        if (authState !is AuthTokenState.Authenticated) chatPlayback.stop()
    }
    val defaultProfileStateHolder = koinInject<ProfileStateHolder> {
        parametersOf(null as String?)
    }

    val initialStartDestination = remember {
        if (tokenStorage.authState.value is AuthTokenState.Authenticated) {
            MainTabsDestination
        } else {
            LoginDestination
        }
    }

    LaunchedEffect(authState) {
        if (authState is AuthTokenState.Unauthenticated) {
            val currentRoute = navController.currentBackStackEntry?.destination?.route
            if (currentRoute?.contains("LoginDestination") != true) {
                navController.navigate(LoginDestination) {
                    popUpTo(0) { inclusive = true }
                }
            }
        } else if (authState is AuthTokenState.Authenticated) {
            val currentRoute = navController.currentBackStackEntry?.destination?.route
            if (currentRoute?.contains("LoginDestination") == true) {
                navController.navigate(MainTabsDestination) {
                    popUpTo(LoginDestination) { inclusive = true }
                }
            }
        }
    }

    val overlayStack = remember { mutableStateListOf<SubscreenEntry>() }
    var overlayIdCounter by remember { mutableStateOf(0L) }
    var overlayProgress by remember { mutableFloatStateOf(0f) }
    val enteredIds = remember { mutableStateMapOf<Long, Boolean>() }
    val subscreenStateHolder = rememberSaveableStateHolder()

    fun pushOverlay(screen: FlowSubscreen) {
        overlayIdCounter += 1L
        overlayStack.add(SubscreenEntry(id = overlayIdCounter, screen = screen))
        overlayProgress = 1f
    }

    fun popOverlay() {
        if (overlayStack.isNotEmpty()) {
            val removed = overlayStack.removeAt(overlayStack.lastIndex)
            enteredIds.remove(removed.id)
        }
        overlayProgress = 0f
    }

    fun openPlaybackMessage(target: ChatPlaybackTarget) {
        val conversationId = target.conversationId ?: 0L
        if (conversationId <= 0L && target.peerUserId.isBlank()) return
        pushOverlay(
            FlowSubscreen.DirectChat(
                conversationId = conversationId,
                peerUserId = target.peerUserId,
                peerDisplayName = target.peerName,
                peerAvatarUrl = target.peerAvatarUrl,
                isSavedMessages = target.isSavedMessages,
                anchorMessageId = target.message.id.takeIf { it > 0L },
            ),
        )
    }

    LaunchedEffect(overlayStack.size) {
        val activeIds = overlayStack.map { it.id }.toSet()
        val toRemove = enteredIds.keys.filter { it !in activeIds }
        toRemove.forEach { enteredIds.remove(it) }
    }

    LaunchedEffect(navController) {
        FlowDeepLinkHandler.deepLinks.collect { uriString ->
            handleFlowDeepLink(
                uriString = uriString,
                navController = navController,
                onOpenSubscreen = { pushOverlay(it) },
            )
        }
    }

    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val isSubscreenOpen = overlayStack.isNotEmpty()

    var hostedFullscreenViewer by remember { mutableStateOf<HostedFullscreenImageViewer?>(null) }
    val postCacheById = remember { mutableStateMapOf<String, Post>() }

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        NavHost(
            navController = navController,
            startDestination = initialStartDestination,
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = overlayProgress
                    var scale = if (overlayStack.size == 1) {
                        0.95f + (0.05f * p)
                    } else if (overlayStack.size > 1) {
                        0.95f
                    } else {
                        1f
                    }
                    if (overlayStack.size == 1) {
                        translationX = -size.width * 0.12f * (1f - p)
                    } else if (overlayStack.size > 1) {
                        translationX = -size.width * 0.12f
                    }
                    val vState = hostedFullscreenViewer?.state
                    if (vState != null && vState.phase != ViewerPhase.Closed) {
                        val densityVal = density.density
                        val dismissThresholdPx = 140f * densityVal
                        val dismissProgress = (kotlin.math.abs(vState.dismissOffsetY) / (dismissThresholdPx * 1.5f)).coerceIn(0f, 1f)
                        val bgScale = calculateViewerBackgroundScale(
                            phase = vState.phase,
                            transitionProgress = vState.transitionProgress,
                            dismissProgress = dismissProgress,
                            closeSceneStartProgress = vState.closeSceneStartProgress,
                            zoomScale = -0.05f,
                        )
                        scale *= bgScale
                        val cornerRadiusDp = calculateViewerBackgroundCornerRadius(
                            phase = vState.phase,
                            transitionProgress = vState.transitionProgress,
                            dismissProgress = dismissProgress,
                            closeSceneStartProgress = vState.closeSceneStartProgress,
                            maxCornerRadiusDp = 16f,
                        )
                        if (cornerRadiusDp > 0.5f) {
                            clip = true
                            shape = RoundedCornerShape(cornerRadiusDp.dp)
                        }
                    }
                    val overlayP = overlayState.revealProgress.coerceIn(0f, 1f)
                    if (overlayP > 0.001f) {
                        scale *= (1f - (0.09f * overlayP))
                        val maxTranslationY = with(density) { 30.dp.toPx() }
                        translationY = maxTranslationY * overlayP
                        if (overlayP > 0.01f) {
                            clip = true
                            shape = RoundedCornerShape(24.dp)
                        }
                    }
                    scaleX = scale
                    scaleY = scale
                }
                .then(
                    if (isSubscreenOpen) Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } else Modifier
                ),
        ) {
            composable<LoginDestination> {
                val loginViewModel = koinInject<LoginViewModel>()
                val loginState by loginViewModel.state.collectAsState()

                LaunchedEffect(loginState) {
                    when (loginState) {
                        is LoginState.Authenticated -> {
                            navController.navigate(MainTabsDestination) {
                                popUpTo(LoginDestination) { inclusive = true }
                            }
                        }
                        is LoginState.PendingRegistration -> {
                            navController.navigate(CreateProfileDestination) {
                                popUpTo(LoginDestination) { inclusive = false }
                            }
                        }
                        else -> Unit
                    }
                }

                LoginScreen(
                    isLoading = loginState is LoginState.Loading,
                    onLoginClick = { loginViewModel.signInWithGoogle() },
                )
            }

            composable<CreateProfileDestination> {
                val createProfileStateHolder = koinInject<CreateProfileStateHolder>()
                val createProfileState by createProfileStateHolder.state.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(createProfileStateHolder) {
                    createProfileStateHolder.events.collect { event ->
                        when (event) {
                            is CreateProfileStateHolder.Event.Completed -> {
                                navController.navigate(MainTabsDestination) {
                                    popUpTo(LoginDestination) { inclusive = true }
                                }
                            }
                            is CreateProfileStateHolder.Event.ShowMessage -> {
                                snackbarHostState.showSnackbar(event.message)
                            }
                            else -> Unit
                        }
                    }
                }

                CreateProfileScreen(
                    state = createProfileState,
                    snackbarHostState = snackbarHostState,
                    onNameChange = createProfileStateHolder::updateName,
                    onUsernameChange = createProfileStateHolder::updateUsername,
                    onBiographyChange = createProfileStateHolder::updateBio,
                    onDoneClick = createProfileStateHolder::createProfile,
                )
            }

            composable<MainTabsDestination> {
                MainTabsScreen(
                    isTopScreen = !isSubscreenOpen,
                    chatPlaybackBar = { SharedChatPlaybackBar(::openPlaybackMessage) },
                    floatingChatVideo = { FloatingChatVideo(::openPlaybackMessage) },
                    onNavigateToPost = { postId ->
                        pushOverlay(
                            FlowSubscreen.PostDetail(
                                postId = postId,
                                presentation = PostPresentation.FullScreen,
                            )
                        )
                    },
                    onNavigateToPostWithModel = { postModel ->
                        postCacheById[postModel.postId] = postModel.toPost()
                        overlayState.show(FlowOverlay.ViewPost(postModel))
                    },
                    onNavigateToCreatePost = {
                        overlayState.show(FlowOverlay.CreatePost)
                    },
                    onNavigateToChat = { convId, peerId, name, avatar, isSaved ->
                        pushOverlay(
                            FlowSubscreen.DirectChat(
                                conversationId = convId,
                                peerUserId = peerId,
                                peerDisplayName = name,
                                peerAvatarUrl = avatar,
                                isSavedMessages = isSaved,
                            )
                        )
                    },
                    onNavigateToProfile = { userId ->
                        pushOverlay(FlowSubscreen.Profile(userId = userId))
                    },
                    onNavigateToComments = { postId ->
                        pushOverlay(FlowSubscreen.Comments(postId = postId))
                    },
                    onNavigateToCommentsWithPost = { post ->
                        postCacheById[post.id] = post
                        pushOverlay(FlowSubscreen.Comments(postId = post.id))
                    },
                    onNavigateToSearch = {
                        pushOverlay(FlowSubscreen.SearchUsers)
                    },
                    onNavigateToEditProfileWithData = { data ->
                        overlayState.show(FlowOverlay.EditProfile(data))
                    },
                    onNavigateToEditProfile = { userId ->
                        val user = (defaultProfileStateHolder.state.value as? ProfileScreenState.Success)?.toActionContext()
                        overlayState.show(
                            FlowOverlay.EditProfile(
                                user?.toEditProfileOverlayData() ?: EditProfileOverlayData(
                                    name = "",
                                    username = if (userId != "self") userId else "",
                                    bio = "",
                                    avatarUrl = null,
                                    backgroundUrl = null,
                                )
                            )
                        )
                    },
                    onNavigateToEditPost = { postItem ->
                        overlayState.show(FlowOverlay.EditPost(postItem))
                    },
                    onNavigateToReplies = {
                        pushOverlay(FlowSubscreen.Replies)
                    },
                    onNavigateToSettings = {
                        pushOverlay(FlowSubscreen.Settings)
                    },
                    onNavigateToBump = { slug ->
                        overlayState.show(FlowOverlay.ProfileBump(slug))
                    },
                )
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val widthPx = with(density) { maxWidth.toPx() }
            val topIndex = overlayStack.lastIndex

            overlayStack.forEachIndexed { index, entry ->
                val isTop = index == topIndex
                val isUnderlay = index == topIndex - 1
                val entryKey = "subscreen_${entry.id}_${entry.screen}"

                val layerModifier = Modifier
                    .fillMaxSize()
                    .zIndex(index.toFloat() + 1f)
                    .then(
                        if (isUnderlay) {
                            Modifier.graphicsLayer {
                                translationX = -widthPx * 0.12f * (1f - overlayProgress)
                            }
                        } else if (!isTop) {
                            Modifier.graphicsLayer {
                                translationX = -widthPx * 0.12f
                            }
                        } else {
                            Modifier
                        }
                    )

                val movableOverlayContent = remember(entry.id) {
                    movableContentOf { isTopScreen: Boolean, close: () -> Unit ->
                        subscreenStateHolder.SaveableStateProvider(entryKey) {
                            key(entryKey) {
                                SubscreenContent(
                                    subscreen = entry.screen,
                                    isTopScreen = isTopScreen,
                                    onClose = close,
                                    pushOverlay = { pushOverlay(it) },
                                    postCacheById = postCacheById,
                                    overlayState = overlayState,
                                    defaultProfileStateHolder = defaultProfileStateHolder,
                                    onPresentFullscreenViewer = { hostedFullscreenViewer = it },
                                    onOpenPlaybackMessage = ::openPlaybackMessage,
                                )
                            }
                        }
                    }
                }

                if (isTop) {
                    val animateIn = enteredIds[entry.id] != true
                    LaunchedEffect(entry.id) {
                        enteredIds[entry.id] = true
                    }
                    SwipeBackOverlay(
                        onClose = { popOverlay() },
                        onProgressChange = { overlayProgress = it },
                        entryKey = entry.id,
                        animateIn = animateIn,
                        modifier = layerModifier,
                    ) {
                        movableOverlayContent(true) { popOverlay() }
                    }
                } else {
                    Box(modifier = layerModifier) {
                        movableOverlayContent(false) {}
                    }
                }
            }
        }

        FlowOverlayHost(
            overlayState = overlayState,
            onNavigateToProfile = { userId ->
                pushOverlay(FlowSubscreen.Profile(userId = userId))
            },
            profileStateHolder = defaultProfileStateHolder,
            onNavigateToComments = { postId ->
                pushOverlay(FlowSubscreen.Comments(postId = postId))
            },
            onPresentFullscreenViewer = { viewer ->
                hostedFullscreenViewer = viewer
            },
            modifier = Modifier.graphicsLayer {
                val vState = hostedFullscreenViewer?.state
                if (vState != null && vState.phase != ViewerPhase.Closed) {
                    val densityVal = density.density
                    val dismissThresholdPx = 140f * densityVal
                    val dismissProgress = (kotlin.math.abs(vState.dismissOffsetY) / (dismissThresholdPx * 1.5f)).coerceIn(0f, 1f)
                    val bgScale = calculateViewerBackgroundScale(
                        phase = vState.phase,
                        transitionProgress = vState.transitionProgress,
                        dismissProgress = dismissProgress,
                        closeSceneStartProgress = vState.closeSceneStartProgress,
                        zoomScale = -0.05f,
                    )
                    scaleX = bgScale
                    scaleY = bgScale
                    val cornerRadiusDp = calculateViewerBackgroundCornerRadius(
                        phase = vState.phase,
                        transitionProgress = vState.transitionProgress,
                        dismissProgress = dismissProgress,
                        closeSceneStartProgress = vState.closeSceneStartProgress,
                        maxCornerRadiusDp = 16f,
                    )
                    if (cornerRadiusDp > 0.5f) {
                        clip = true
                        shape = RoundedCornerShape(cornerRadiusDp.dp)
                    }
                }
            },
        )

        hostedFullscreenViewer?.let { viewer ->
            viewer.modelProvider()?.let { model ->
                FullscreenImageViewer(
                    model = model,
                    state = viewer.state,
                    onAction = viewer.onAction,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(100f),
                )
            }
        }
    }
}
