package me.floow.app.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.auth_cleanup_failed
import flow.shared.generated.resources.auth_retry
import flow.shared.generated.resources.auth_sign_in_failed
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.shared.auth.AccountLogout
import me.floow.domain.models.Post
import me.floow.shared.chats.ui.ChatPlaybackTarget
import me.floow.shared.chats.ui.FloatingChatVideo
import me.floow.shared.chats.ui.LocalChatPlayback
import me.floow.shared.chats.ui.SharedChatPlaybackBar
import me.floow.shared.chats.ui.rememberChatPlaybackSession
import me.floow.shared.login.ui.createprofile.CreateProfileScreen
import me.floow.shared.login.ui.login.LoginScreen
import me.floow.shared.login.platform.showToast
import me.floow.shared.login.uilogic.createprofile.CreateProfileStateHolder
import me.floow.shared.profile.ui.segments.summary.LocalProfilePhotoViewer
import me.floow.shared.profile.ui.segments.summary.ProfilePhotoViewerHost
import me.floow.shared.profile.uilogic.ProfileScreenState
import me.floow.shared.profile.uilogic.ProfileStateHolder
import me.floow.shared.profile.uilogic.edit.EditProfileOverlayData
import me.floow.shared.profile.uilogic.toActionContext
import me.floow.shared.profile.uilogic.toEditProfileOverlayData
import me.floow.uikit.components.media.viewer2.FullscreenImageViewer
import me.floow.uikit.components.media.viewer2.FullscreenImageViewerAction
import me.floow.uikit.components.media.viewer2.HostedFullscreenImageViewer
import me.floow.uikit.components.media.viewer2.ViewerPhase
import me.floow.uikit.components.media.viewer2.calculateViewerBackgroundCornerRadius
import me.floow.uikit.components.media.viewer2.calculateViewerBackgroundScale
import me.floow.uikit.util.SwipeBackOverlay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

private const val SubscreenLayer = 1f
private const val SheetLayer = 2f
private const val HostedViewerLayer = 3f

/** Dispose or close only the fullscreen viewer belonging to the emitting surface. */
internal class NavigationViewerHost<Viewer : Any>(private val dismiss: (Viewer) -> Unit) {
    private data class Request<V>(val owner: Any, val viewer: V)
    private var request by mutableStateOf<Request<Viewer>?>(null)

    fun activeFor(owner: Any?): Viewer? = request?.takeIf { it.owner == owner }?.viewer

    fun publish(owner: Any, foregroundOwner: Any?, viewer: Viewer?) {
        if (viewer == null) {
            if (request?.owner == owner) request = null
        } else if (owner == foregroundOwner) {
            val old = request
            if (old != null && old.viewer !== viewer) {
                request = null
                dismiss(old.viewer)
            }
            request = Request(owner, viewer)
        } else {
            dismiss(viewer)
        }
    }

    fun dismissUnless(owner: Any?) {
        request?.takeIf { it.owner != owner }?.let { old ->
            request = null
            dismiss(old.viewer)
        }
    }
}

@Composable
fun FlowRootNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
) {
    val auth = koinInject<AuthenticationManager>()
    val authState by auth.authenticationStateFlow.collectAsState()
    val result = (authState as? AuthState.HasResult)?.authenticationResult
    val isSignedIn = result is AuthenticationResult.Success && !result.isRegistration
    // Separate account-owned UI from the sign-in graph. A logout disposes every
    // subscreen, sheet, fullscreen viewer and saved child state at once.
    key(isSignedIn, (result as? AuthenticationResult.Success)?.sessionGeneration) {
        val chatPlayback = rememberChatPlaybackSession()
        DisposableEffect(chatPlayback) { onDispose { chatPlayback.stop() } }
        CompositionLocalProvider(
            LocalChatPlayback provides chatPlayback,
            me.floow.uikit.components.media.viewer2.LocalViewerPhotoMenu provides { url, expanded, dismiss ->
                me.floow.shared.chats.ui.ViewerPhotoMenu(url, expanded, dismiss)
            },
        ) {
            ProfilePhotoViewerHost(modifier) {
                FlowRootNavigation(navController, Modifier.fillMaxSize(), auth, authState, isSignedIn)
            }
        }
    }
}

@Composable
private fun FlowRootNavigation(
    navController: NavHostController,
    modifier: Modifier,
    auth: AuthenticationManager,
    authState: AuthState,
    isSignedIn: Boolean,
) {
    val overlayState = rememberFlowOverlayState()
    val density = LocalDensity.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val profilePhoto = LocalProfilePhotoViewer.current
    val defaultProfileStateHolder = if (isSignedIn) {
        koinInject<ProfileStateHolder> { parametersOf(null as String?) }.also { holder ->
            DisposableEffect(holder) { onDispose(holder::dispose) }
        }
    } else null

    val initialStartDestination = remember {
        if (isSignedIn) MainTabsDestination else LoginDestination
    }

    val latestAuthState by rememberUpdatedState(authState)
    val authResult = (authState as? AuthState.HasResult)?.authenticationResult
    LaunchedEffect(authState, navController) {
        val current = navController.currentBackStackEntry ?: navController.currentBackStackEntryFlow.first()
        when {
            isSignedIn && !current.destination.hasRoute<MainTabsDestination>() -> {
                navController.navigate(MainTabsDestination) {
                    popUpTo(navController.graph.id) { inclusive = false }
                    launchSingleTop = true
                }
            }
            authResult is AuthenticationResult.Success && authResult.isRegistration &&
                !current.destination.hasRoute<CreateProfileDestination>() -> {
                navController.navigate(CreateProfileDestination) { launchSingleTop = true }
            }
            !isSignedIn && authResult !is AuthenticationResult.Success &&
                authState != AuthState.HandlingOAuth &&
                !current.destination.hasRoute<LoginDestination>() -> {
                navController.navigate(LoginDestination) {
                    popUpTo(navController.graph.id) { inclusive = false }
                    launchSingleTop = true
                }
            }
        }
    }

    val overlayStack = remember { mutableStateListOf<SubscreenEntry>() }
    var overlayIdCounter by remember { mutableStateOf(0L) }
    var overlayProgress by remember { mutableFloatStateOf(0f) }
    val enteredIds = remember { mutableStateMapOf<Long, Boolean>() }
    val subscreenStateHolder = rememberSaveableStateHolder()

    fun pushOverlay(screen: FlowSubscreen, headerFlight: ProfileHeaderFlight? = null) {
        overlayIdCounter += 1L
        overlayStack.add(SubscreenEntry(id = overlayIdCounter, screen = screen, profileHeaderFlight = headerFlight))
        overlayProgress = 1f
    }

    fun popOverlay() {
        if (overlayStack.isNotEmpty()) {
            val removed = overlayStack.removeAt(overlayStack.lastIndex)
            enteredIds.remove(removed.id)
            subscreenStateHolder.removeState("subscreen_${removed.id}_${removed.screen}")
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

    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val isSubscreenOpen = overlayStack.isNotEmpty()
    val sheetOwner = overlayState.viewerOwner
    val viewerOwner = sheetOwner ?: overlayStack.lastOrNull()?.id
    val foregroundOwner by rememberUpdatedState(viewerOwner)
    val viewerHost = remember {
        NavigationViewerHost<HostedFullscreenImageViewer> { it.onAction(FullscreenImageViewerAction.CloseAnimationFinished) }
    }
    val hostedFullscreenViewer = viewerHost.activeFor(viewerOwner)
    val rootViewerVisible = hostedFullscreenViewer?.state?.visible == true || profilePhoto?.isVisible == true
    val appForeground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val contentIsForeground = appForeground && sheetOwner == null && !rootViewerVisible
    val mainIsForeground = contentIsForeground && !isSubscreenOpen &&
        currentBackStackEntry?.destination?.hasRoute<MainTabsDestination>() == true
    LaunchedEffect(viewerOwner) { viewerHost.dismissUnless(viewerOwner) }
    val presentSheetViewer: ((HostedFullscreenImageViewer?) -> Unit)? = sheetOwner?.let { owner ->
        remember(owner) { { viewer: HostedFullscreenImageViewer? -> viewerHost.publish(owner, foregroundOwner, viewer) } }
    }
    val postCacheById = remember { mutableStateMapOf<String, Post>() }

    LaunchedEffect(navController, isSignedIn) {
        if (!isSignedIn) return@LaunchedEffect
        navController.currentBackStackEntryFlow.first { it.destination.hasRoute<MainTabsDestination>() }
        FlowDeepLinkHandler.pending.entries.collect { entries ->
            for (entry in entries) {
                if (entry.recipientUserId != null && entry.recipientUserId != auth.getSelfUserIdOrNull()) {
                    FlowDeepLinkHandler.pending.acknowledge(entry)
                    continue
                }
                overlayState.clear()
                viewerHost.dismissUnless(null)
                profilePhoto?.dismissCurrent()
                val screen = entry.link.toSubscreen()
                if (overlayStack.lastOrNull()?.screen != screen) pushOverlay(screen)
                FlowDeepLinkHandler.pending.acknowledge(entry)
            }
        }
    }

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
                        scale *= (1f - (FlowSheetBackgroundScaleDelta * overlayP))
                        val maxTranslationY = with(density) { FlowSheetBackgroundShift.toPx() }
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
                    if (isSubscreenOpen || sheetOwner != null || rootViewerVisible) Modifier
                        .semantics { hideFromAccessibility() }
                        .pointerInput(Unit) {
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
                val scope = rememberCoroutineScope()
                val loginAuthState = latestAuthState
                val signInFailed = stringResource(Res.string.auth_sign_in_failed)
                LaunchedEffect(loginAuthState) {
                    if ((loginAuthState as? AuthState.HasResult)?.authenticationResult == AuthenticationResult.Failure) {
                        showToast(signInFailed)
                    }
                }

                LoginScreen(
                    isLoading = loginAuthState == AuthState.Restoring || loginAuthState == AuthState.HandlingOAuth ||
                        loginAuthState == AuthState.EndingSession || loginAuthState == AuthState.SessionCleanupFailed,
                    onLoginClick = { scope.launch { auth.startGoogleAuthentication() } },
                )

                if (loginAuthState == AuthState.SessionCleanupFailed) {
                    val logout = koinInject<AccountLogout>()
                    AlertDialog(
                        onDismissRequest = {},
                        text = { Text(stringResource(Res.string.auth_cleanup_failed)) },
                        confirmButton = {
                            TextButton(onClick = { scope.launch { logout.logout() } }) {
                                Text(stringResource(Res.string.auth_retry))
                            }
                        },
                    )
                }
            }

            composable<CreateProfileDestination> {
                val createProfileStateHolder = koinInject<CreateProfileStateHolder>()
                DisposableEffect(createProfileStateHolder) { onDispose(createProfileStateHolder::dispose) }
                val createProfileState by createProfileStateHolder.state.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(createProfileStateHolder) {
                    createProfileStateHolder.events.collect { event ->
                        when (event) {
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
                val profileHolder = defaultProfileStateHolder ?: return@composable
                MainTabsScreen(
                    isTopScreen = mainIsForeground,
                    profileStateHolder = profileHolder,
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
                        val user = (profileHolder.state.value as? ProfileScreenState.Success)?.toActionContext()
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

        BoxWithConstraints(modifier = Modifier.fillMaxSize().zIndex(SubscreenLayer)) {
            val widthPx = with(density) { maxWidth.toPx() }
            val topIndex = overlayStack.lastIndex

            overlayStack.forEachIndexed { index, entry ->
                if (index < topIndex - 1) return@forEachIndexed
                val profileHolder = defaultProfileStateHolder ?: return@forEachIndexed
                key(entry.id) {
                    val isTop = index == topIndex
                    val isUnderlay = index == topIndex - 1
                    val isForeground = isTop && contentIsForeground
                    val presentViewer: (HostedFullscreenImageViewer?) -> Unit = remember(entry.id) {
                        { viewer -> viewerHost.publish(entry.id, foregroundOwner, viewer) }
                    }
                    val entryKey = "subscreen_${entry.id}_${entry.screen}"

                    val layerModifier = Modifier
                        .fillMaxSize()
                        .zIndex(index.toFloat() + 1f)
                        .then(if (isForeground) Modifier else Modifier.semantics { hideFromAccessibility() })
                        .then(
                            if (isUnderlay) {
                                Modifier.graphicsLayer {
                                    translationX = -widthPx * 0.12f * (1f - overlayProgress)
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
                                        pushOverlay = { if (overlayStack.lastOrNull()?.id == entry.id) pushOverlay(it) },
                                        onOpenChatProfile = { profile, flight ->
                                            if (overlayStack.lastOrNull()?.id == entry.id) pushOverlay(profile, flight)
                                        },
                                        profileHeaderFlight = entry.profileHeaderFlight,
                                        replaceOverlay = { screen ->
                                            if (overlayStack.lastOrNull()?.id == entry.id) {
                                                popOverlay()
                                                pushOverlay(screen)
                                            }
                                        },
                                        postCacheById = postCacheById,
                                        overlayState = overlayState,
                                        defaultProfileStateHolder = profileHolder,
                                        onPresentFullscreenViewer = presentViewer,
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
                            gesturesEnabled = isForeground,
                            modifier = layerModifier,
                        ) {
                            movableOverlayContent(isForeground) { popOverlay() }
                        }
                    } else {
                        Box(modifier = layerModifier) {
                            movableOverlayContent(false) {}
                        }
                    }
                }
            }
            val headerFlight = overlayStack.lastOrNull()?.profileHeaderFlight
            if (headerFlight != null) {
                ProfileHeaderTransitionLayer(
                    flight = headerFlight,
                    swipeProgress = { overlayProgress },
                    modifier = Modifier.zIndex(overlayStack.size.toFloat() + 1f),
                )
            }
        }

        FlowOverlayHost(
            overlayState = overlayState,
            mainContentMovesWithSheet = !isSubscreenOpen,
            onNavigateToProfile = { userId ->
                pushOverlay(FlowSubscreen.Profile(userId = userId))
            },
            profileStateHolder = defaultProfileStateHolder,
            onNavigateToComments = { postId ->
                pushOverlay(FlowSubscreen.Comments(postId = postId))
            },
            onPresentFullscreenViewer = presentSheetViewer,
            modifier = Modifier.zIndex(SheetLayer)
                .then(if (rootViewerVisible) Modifier.semantics { hideFromAccessibility() } else Modifier)
                .graphicsLayer {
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
                        .zIndex(HostedViewerLayer),
                )
            }
        }
    }
}
