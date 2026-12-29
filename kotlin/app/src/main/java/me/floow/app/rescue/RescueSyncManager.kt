package me.floow.app.rescue

import android.content.Context
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.bearerAuth
import io.ktor.client.statement.bodyAsText
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.floow.api.util.ApiConfig
import me.floow.database.AppDatabase
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.AuthState
import me.floow.domain.utils.Logger

@Serializable
data class RescueProfilePayload(
	@SerialName("user_id") val userId: String,
	@SerialName("email") val email: String = "",
	@SerialName("username") val username: String? = null,
	@SerialName("name") val name: String? = null,
	@SerialName("avatar_url") val avatarUrl: String? = null,
	@SerialName("background_url") val backgroundUrl: String? = null,
	@SerialName("bio") val bio: String? = null,
	@SerialName("total_likes_received") val totalLikesReceived: Long = 0
)

@Serializable
data class RescuePostPayload(
	@SerialName("post_id") val postId: String,
	@SerialName("author_id") val authorId: String,
	@SerialName("author_name") val authorName: String? = null,
	@SerialName("author_username") val authorUsername: String? = null,
	@SerialName("author_avatar_url") val authorAvatarUrl: String? = null,
	@SerialName("description") val description: String? = null,
	@SerialName("category") val category: String,
	@SerialName("image_urls") val imageUrls: List<String> = emptyList(),
	@SerialName("created_at") val createdAt: Long,
	@SerialName("likes_count") val likesCount: Int = 0,
	@SerialName("comments_count") val commentsCount: Int = 0
)

@Serializable
data class RescueSyncRequest(
    @SerialName("contract_version") val contractVersion: Int,
	@SerialName("profile") val profile: RescueProfilePayload? = null,
	@SerialName("posts") val posts: List<RescuePostPayload> = emptyList()
)

private const val RESCUE_CONTRACT_VERSION = 2
private val rescueJson = Json { ignoreUnknownKeys = true }

internal fun encodeRescueRequest(profile: RescueProfilePayload?, posts: List<RescuePostPayload>): String =
    rescueJson.encodeToString(RescueSyncRequest(RESCUE_CONTRACT_VERSION, profile, posts))

@Serializable
internal data class RescuePostResult(
    @SerialName("post_id") val postId: String,
    val status: String,
)

@Serializable
internal data class RescueSyncAck(
    val success: Boolean = false,
    @SerialName("user_id") val userId: Long? = null,
    @SerialName("profile_saved") val profileSaved: Boolean = false,
    @SerialName("maintenance_ok") val maintenanceOk: Boolean = false,
    @SerialName("post_results") val posts: List<RescuePostResult> = emptyList(),
) {
    fun confirms(ownerId: String, expectedPostIds: Set<String>): Boolean =
        success && userId?.toString() == ownerId && profileSaved && maintenanceOk &&
            posts.size == expectedPostIds.size && posts.all { it.status == "saved" || it.status == "already_present" } &&
            posts.mapTo(hashSetOf()) { it.postId } == expectedPostIds
}

class RescueSyncManager(
    private val context: Context,
    private val database: AppDatabase,
    private val httpClient: HttpClient,
    private val apiConfig: ApiConfig,
    private val authenticationManager: AuthenticationManager,
    private val logger: Logger,
) {
    private companion object {
        const val RESCUE_PREFS = "flowme.rescue_sync"
        const val AUTH_PREFS = "flowme.auth"
        const val AUTH_TOKEN_KEY = "authToken"
        const val AUTH_USER_ID_KEY = "authUserId"
        const val BATCH_SIZE = 50
    }

    private val syncMutex = Mutex()

    suspend fun syncIfNeeded(): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock { syncLegacyAccount() }
    }

    private suspend fun syncLegacyAccount(): Boolean {
        val authPrefs = context.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val rescuePrefs = context.getSharedPreferences(RESCUE_PREFS, Context.MODE_PRIVATE)
        val legacyOwner = authPrefs.getString(AUTH_USER_ID_KEY, null)?.takeIf(String::isNotBlank)
        val oldToken = authPrefs.getString(AUTH_TOKEN_KEY, null)?.takeIf(String::isNotBlank)
        // No legacy account to inspect. Never recover another account using a cached arbitrary profile.
        if (legacyOwner == null && oldToken == null) return true
        authenticationManager.authenticationStateFlow.first { it != AuthState.Restoring }
        val activeOwner = authenticationManager.getSelfUserIdOrNull() ?: return false
        val owner = legacyOwner ?: activeOwner
        if (activeOwner != owner) return false

        val completedKey = "verified_v4_$owner"
        val cursorKey = "post_cursor_v4_$owner"
        val profileKey = "profile_v4_$owner"
        if (rescuePrefs.getBoolean(completedKey, false)) return true

        var after = rescuePrefs.getString(cursorKey, "").orEmpty()
        var includeProfile = !rescuePrefs.getBoolean(profileKey, false)
        val profile = database.profileDao().getProfile(owner)
        val url = "${apiConfig.apiUrl.trimEnd('/')}/rescue/sync"
        return try {
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (authenticationManager.getSelfUserIdOrNull() != owner) return false
                val token = authenticationManager.getAuthTokenOrNull() ?: return false
                val pending = database.postsDao().getRescueBatch(owner, after, BATCH_SIZE)
                val page = pending.distinctBy { it.postId }.map { post ->
                    RescuePostPayload(
                        postId = post.postId,
                        authorId = post.authorId,
                        authorName = post.authorName,
                        authorUsername = post.authorUsername,
                        authorAvatarUrl = post.authorAvatarUrl,
                        description = post.description,
                        category = post.category,
                        imageUrls = post.imageUrls,
                        createdAt = post.createdAt,
                        likesCount = post.likesCount,
                        commentsCount = post.commentsCount,
                    )
                }
                val profilePayload = if (!includeProfile) null else RescueProfilePayload(
                    userId = owner,
                    username = profile?.username,
                    name = profile?.name,
                    avatarUrl = profile?.avatarUrl,
                    backgroundUrl = profile?.backgroundUrl,
                    bio = profile?.description,
                    totalLikesReceived = profile?.totalLikesReceived?.toLong() ?: 0L,
                )
                val response = httpClient.post(url) {
                    bearerAuth(token)
                    contentType(ContentType.Application.Json)
                    setBody(encodeRescueRequest(profilePayload, page))
                }
                if (!response.status.isSuccess() && response.status != HttpStatusCode.UnprocessableEntity) return false
                val ack = rescueJson.decodeFromString<RescueSyncAck>(response.bodyAsText())
                if (authenticationManager.getSelfUserIdOrNull() != owner || ack.userId?.toString() != owner) return false
                if (includeProfile && ack.profileSaved) {
                    if (!rescuePrefs.edit().putBoolean(profileKey, true).commit()) return false
                    includeProfile = false
                }
                val expectedIds = page.mapTo(hashSetOf()) { it.postId }
                if (!ack.confirms(owner, expectedIds)) {
                    logger.d("RescueSyncManager", "Recovery remains incomplete")
                    return false
                }
                after = pending.lastOrNull()?.postId ?: after
                if (!rescuePrefs.edit().putString(cursorKey, after).commit()) return false
                if (pending.size < BATCH_SIZE) break
            }
            rescuePrefs.edit()
                .putBoolean(completedKey, true)
                .putBoolean("is_synced_v2", true)
                .putBoolean("is_migration_completed_v2", true)
                .commit()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            logger.d("RescueSyncManager", "Could not confirm recovery")
            false
        }
    }
}
