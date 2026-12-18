package me.floow.shared.auth

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.floow.database.AppDatabase
import me.floow.database.clearAccountRows
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.cache.ProfileCacheProvider
import me.floow.domain.cache.UserProfileCacheProvider
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.data.repos.PendingPostMediaStore
import me.floow.shared.chats.uilogic.session.SharedChatSessionCache
import me.floow.shared.media.outbox.MediaOutboxEngine
import me.floow.shared.media.outbox.PostOutbox
import me.floow.shared.profile.image.chatOutboxDirectory
import me.floow.shared.push.PushTokenRegistrar

class AccountLogout(
    private val auth: AuthenticationManager,
    private val database: AppDatabase,
    private val media: MediaOutboxEngine,
    private val posts: PostOutbox,
    private val files: PendingPostMediaStore,
    private val chats: SharedChatSessionCache,
    private val notifications: NotificationsRealtimeRepository,
    private val push: PushTokenRegistrar?,
    private val profile: ProfileCacheProvider?,
    private val users: UserProfileCacheProvider?,
) {
    private val lock = Mutex()

    suspend fun logout() = withContext(NonCancellable) {
        lock.withLock {
            runCatching { withTimeoutOrNull(3000) { push?.revoke() } }
            notifications.stop(resetState = true)
            auth.clearAuth()
            posts.stopActive()
            media.clearAccount()
            chats.clear()
            profile?.clearSelfProfile()
            users?.clearUserProfile()
            val staged = database.pendingPostMutationDao().observeAllPendingForSelf().first().map { it.commandId } +
                database.directChatsDao().getActiveMediaCommands().map { chatOutboxDirectory(it.clientMessageId) }
            database.clearAccountRows()
            runCatching { me.floow.shared.profile.ui.settings.PlatformMediaCacheManager.clearCache() }
            staged.forEach { runCatching { files.deleteStaged(it) } }
        }
    }
}
