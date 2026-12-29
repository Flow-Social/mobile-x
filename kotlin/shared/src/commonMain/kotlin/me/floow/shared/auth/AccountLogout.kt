package me.floow.shared.auth

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.app.navigation.FlowDeepLinkHandler
import me.floow.database.AppDatabase
import me.floow.database.clearAccountRows
import me.floow.domain.auth.models.AuthenticationResult
import me.floow.domain.cache.ProfileCacheProvider
import me.floow.domain.cache.UserProfileCacheProvider
import me.floow.domain.data.repos.ChatsRepository
import me.floow.shared.chats.uilogic.ChatsListRepository
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.auth.AccountWork
import me.floow.domain.utils.Logger
import me.floow.shared.chats.media.ChatMediaDraftStore
import me.floow.shared.chats.uilogic.ConversationActivityStore
import me.floow.shared.chats.uilogic.session.SharedChatSessionCache
import me.floow.shared.media.outbox.MediaOutboxEngine
import me.floow.shared.media.outbox.PostOutbox
import me.floow.shared.media.outbox.decodeImagePayload
import me.floow.shared.profile.image.chatOutboxDirectory
import me.floow.shared.profile.image.createPendingPostFileStorage
import me.floow.shared.profile.ui.settings.PlatformMediaCacheManager
import me.floow.shared.push.PushTokenRegistrar

class AccountLogout(
    private val auth: CommonAuthenticationManager,
    private val database: AppDatabase,
    private val media: MediaOutboxEngine,
    private val posts: PostOutbox,
    private val chats: SharedChatSessionCache,
    private val notifications: NotificationsRealtimeRepository,
    private val push: PushTokenRegistrar?,
    private val profile: ProfileCacheProvider?,
    private val users: UserProfileCacheProvider?,
    private val activity: ConversationActivityStore,
    private val logger: Logger,
    private val chatRepository: ChatsRepository,
    private val chatList: ChatsListRepository,
    private val chatThread: me.floow.shared.chats.uilogic.direct.ChatThreadRepository,
    private val accountWork: AccountWork,
) {
    // A 401 can arrive in an outbox/realtime job that logout must cancel and join.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val stagedFiles by lazy {
        AccountFileCleanup(createAccountFileCleanupJournal(), createPendingPostFileStorage())
    }

    fun expire(rejectedSession: AuthenticationResult.Success) {
        if (auth.currentSession() != rejectedSession) return
        scope.launch { end(rejectedSession, onlyIfPending = false, revokePush = false) }
    }

    suspend fun logout(): Boolean {
        val expectedSession = auth.currentSession()
        return end(expectedSession, onlyIfPending = expectedSession == null, revokePush = true)
    }

    /** At most one automatic replay per app startup; later failure stays manually retryable. */
    suspend fun resumePendingCleanup(): Boolean =
        end(expectedSession = null, onlyIfPending = true, revokePush = false)

    private suspend fun end(
        expectedSession: AuthenticationResult.Success?,
        onlyIfPending: Boolean,
        revokePush: Boolean,
    ): Boolean = auth.endSession(
        expectedSession = expectedSession,
        onlyIfCleanupPending = onlyIfPending,
        beforeTokenRemoval = {
            val registrar = push
            if (revokePush && auth.getAuthTokenOrNull() != null && registrar != null) {
                val revoked = runCatching { withTimeoutOrNull(3_000) { registrar.revoke() } }.getOrNull()
                if (revoked != true) logger.d("AccountLogout", "Push registration could not be revoked")
            }
        },
        prepareCleanup = { owner ->
            // The common transition already hides the session from normal callers.
            // Join storage writers before taking the snapshot, including on retry.
            chatList.stopAccountWork()
            chatThread.stopAccountWork()
            chatRepository.stopAccountWork()
            notifications.stopAccountWork()
            posts.stopActive()
            media.clearAccount()
            accountWork.stop()
            stagedFiles.prepare { database.buildLogoutFilePlan(owner) }
        },
        cleanup = {
            chats.clear()
            activity.clearAccount()
            ChatMediaDraftStore.clearAccount()
            FlowDeepLinkHandler.pending.clear()
            profile?.clearSelfProfile()
            users?.clearUserProfile()
            stagedFiles.finish(
                clearAccountRows = database::clearJournaledAccountRows,
                clearCaches = PlatformMediaCacheManager::clearCache,
            )
        },
    )
}

internal suspend fun AppDatabase.buildLogoutFilePlan(owner: String?): AccountFileCleanupPlan {
    val departingOwner = owner?.takeIf(String::isNotBlank)
        ?: return planAccountFileCleanup(null, emptyList(), emptyList(), emptyList())
    val postDao = pendingPostMutationDao()
    val activePostDirs = postDao.observeAllPendingForSelf().first()
        .filter { decodeImagePayload(it.imagePayloadJson).ownerId == departingOwner }
        .map { it.commandId }
        .filterNot { it.startsWith("chat_") }
    val chatDao = directChatsDao()
    val terminalChat = chatDao.getTerminalMediaCommandsWithFiles(limit = Int.MAX_VALUE)
        .mapTo(hashSetOf()) { it.clientMessageId }
    val activeChatDirs = chatDao.getActiveMediaCommands()
        .filterNot { it.clientMessageId in terminalChat }
        .map { chatOutboxDirectory(it.clientMessageId) }
    return planAccountFileCleanup(
        owner = departingOwner,
        activeDirectories = activePostDirs + activeChatDirs,
        terminalPostMarkers = postDao.getTerminalPostCleanupForLogout(departingOwner),
        terminalChatDirectories = terminalChat.map(::chatOutboxDirectory),
    )
}

internal suspend fun AppDatabase.clearJournaledAccountRows(plan: AccountFileCleanupPlan) =
    clearAccountRows(plan.departingPostOwner(), plan.terminalPosts.map { it.commandId })
