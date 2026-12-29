package me.floow.api

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import me.floow.api.dto.ApiPost
import me.floow.api.dto.resolveImageVariants
import me.floow.api.dto.resolveImageUrls
import me.floow.api.util.ApiConfig
import me.floow.api.util.HttpClientProvider
import me.floow.api.util.JsonSerializer
import me.floow.api.util.extensions.addAuthTokenHeader
import me.floow.api.util.extensions.logFailureResponse
import me.floow.api.util.extensions.logKtorRequest
import me.floow.api.util.safeApiCall
import me.floow.domain.api.FeedApi
import me.floow.domain.api.models.FeedItem
import me.floow.domain.api.models.GetFeedResponse
import me.floow.domain.api.models.RecordSwipeResponse
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.models.PostImageVariant
import me.floow.domain.utils.Logger

@Serializable
private data class ApiFeedItem(
	val post: ApiPost,
	val reason: String,
	@SerialName("impression_id") val impressionId: String? = null
)

@Serializable
private data class ApiFeedResponse(
	val items: List<ApiFeedItem> = emptyList()
)

@Serializable
private data class ApiRecordSwipeRequest(
	val postId: String,
	val isLiked: Boolean,
	@SerialName("client_action_id") val clientActionId: String? = null
)

@Serializable
private data class ApiUndoSwipeRequest(
	val postId: String,
	@SerialName("client_action_id") val clientActionId: String? = null
)

@Serializable
private data class ApiRecordSwipeResponse(
	val ok: Boolean
)

class FeedApiImpl(
	private val config: ApiConfig,
	private val logger: Logger,
	private val authenticationManager: AuthenticationManager,
	httpClientProvider: HttpClientProvider,
) : FeedApi {
	private val httpClient = httpClientProvider.getClientWithoutHttpCache()

	override suspend fun getFeed(limit: Int): GetFeedResponse {
		return safeApiCall(errorResponse = GetFeedResponse.Error) {
			val authToken = authenticationManager.getAuthTokenOrNull()
				?: return@safeApiCall GetFeedResponse.Error

			val response = requestFeed(authToken = authToken, limit = limit)
			logger.logKtorRequest("FeedApiImpl getFeed", response.call.request)

			val bodyText = response.bodyAsText()
			if (!response.status.isSuccess()) {
				logger.logFailureResponse("FeedApiImpl getFeed", response.status, bodyText)
				return@safeApiCall GetFeedResponse.Error
			}

			val parsed = runCatching { JsonSerializer.decodeFromString<ApiFeedResponse>(bodyText) }
				.getOrNull()
				?: return@safeApiCall GetFeedResponse.Error

			GetFeedResponse.Success(items = parsed.items.map(::mapFeedItem))
		}
	}

	override suspend fun recordSwipe(postId: String, isLiked: Boolean, clientActionId: String?): RecordSwipeResponse {
		return safeApiCall(errorResponse = RecordSwipeResponse.Error) {
			val authToken = authenticationManager.getAuthTokenOrNull()
				?: return@safeApiCall RecordSwipeResponse.Error

			val requestBody = ApiRecordSwipeRequest(postId = postId, isLiked = isLiked, clientActionId = clientActionId)

			val response = httpClient.post("${config.apiUrl}/feed/swipe") {
				addAuthTokenHeader(authToken)
				contentType(ContentType.Application.Json)
				setBody(JsonSerializer.encodeToString(requestBody))
			}

			logger.logKtorRequest("FeedApiImpl recordSwipe", response.call.request)

			val bodyText = response.bodyAsText()
			if (!response.status.isSuccess()) {
				logger.logFailureResponse("FeedApiImpl recordSwipe", response.status, bodyText)
				if (response.status.value in setOf(409, 410, 422)) return@safeApiCall RecordSwipeResponse.Rejected
				return@safeApiCall RecordSwipeResponse.Error
			}

			val parsed = runCatching { JsonSerializer.decodeFromString<ApiRecordSwipeResponse>(bodyText) }.getOrNull()
				?: return@safeApiCall RecordSwipeResponse.Error

			if (!parsed.ok) return@safeApiCall RecordSwipeResponse.Error

			RecordSwipeResponse.Success
		}
	}

	override suspend fun undoSwipe(postId: String, clientActionId: String?): RecordSwipeResponse {
		return safeApiCall(errorResponse = RecordSwipeResponse.Error) {
			val authToken = authenticationManager.getAuthTokenOrNull()
				?: return@safeApiCall RecordSwipeResponse.Error

			val requestBody = ApiUndoSwipeRequest(postId = postId, clientActionId = clientActionId)

			val response = httpClient.post("${config.apiUrl}/feed/swipe/undo") {
				addAuthTokenHeader(authToken)
				contentType(ContentType.Application.Json)
				setBody(JsonSerializer.encodeToString(requestBody))
			}

			logger.logKtorRequest("FeedApiImpl undoSwipe", response.call.request)

			val bodyText = response.bodyAsText()
			if (!response.status.isSuccess()) {
				logger.logFailureResponse("FeedApiImpl undoSwipe", response.status, bodyText)
				if (response.status.value in setOf(409, 410, 422)) return@safeApiCall RecordSwipeResponse.Rejected
				return@safeApiCall RecordSwipeResponse.Error
			}

			val parsed = runCatching { JsonSerializer.decodeFromString<ApiRecordSwipeResponse>(bodyText) }.getOrNull()
				?: return@safeApiCall RecordSwipeResponse.Error

			if (!parsed.ok) return@safeApiCall RecordSwipeResponse.Error

			RecordSwipeResponse.Success
		}
	}

	override suspend fun markShown(impressionId: String, shownAtMillis: Long?): RecordSwipeResponse = safeApiCall(errorResponse = RecordSwipeResponse.Error) {
		if (impressionId.toLongOrNull()?.let { it > 0 } != true) return@safeApiCall RecordSwipeResponse.Rejected
		val token = authenticationManager.getAuthTokenOrNull() ?: return@safeApiCall RecordSwipeResponse.Error
		val response = httpClient.post("${config.apiUrl}/feed/impressions/$impressionId/shown") {
            addAuthTokenHeader(token)
            shownAtMillis?.takeIf { it > 0L }?.let { header("X-Flow-Shown-At-Ms", it.toString()) }
        }
		when {
			response.status.isSuccess() -> RecordSwipeResponse.Success
			response.status.value in setOf(400, 404, 410, 422) -> RecordSwipeResponse.Rejected
			else -> RecordSwipeResponse.Error
		}
	}

	private suspend fun requestFeed(
		authToken: String,
		limit: Int
	): HttpResponse {
		return httpClient.get("${config.apiUrl}/feed") {
			addAuthTokenHeader(authToken)
			url { parameters.append("limit", limit.toString()) }
		}
	}

	private fun mapFeedItem(item: ApiFeedItem): FeedItem {
		val post = item.post
		return FeedItem(
			id = post.id,
			authorId = post.author.id,
			authorName = post.author.name,
			authorUsername = post.author.username,
			authorAvatarUrl = post.author.avatarUrl?.ifBlank { null },
			authorAvatarThumb = post.author.avatarThumb?.ifBlank { null },
			imageUrls = post.content.resolveImageUrls(),
			description = post.content.description,
			category = post.category,
			createdAt = post.createdAt,
			reason = item.reason,
			impressionId = item.impressionId,
			likesCount = post.likesCount,
			commentsCount = post.commentsCount,
			commentersPreview = post.commentersPreview,
			imageVariants = post.content.resolveImageVariants().map { variant ->
				PostImageVariant(
					thumbUrl = variant.thumbUrl,
					fullUrl = variant.fullUrl,
					width = variant.width,
					height = variant.height
				)
			}
		)
	}
}
