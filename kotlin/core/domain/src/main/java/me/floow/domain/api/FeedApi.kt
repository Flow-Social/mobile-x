package me.floow.domain.api

import me.floow.domain.api.models.GetFeedResponse
import me.floow.domain.api.models.RecordSwipeResponse

interface FeedApi {
	suspend fun markShown(impressionId: String, shownAtMillis: Long? = null): RecordSwipeResponse = RecordSwipeResponse.Error
	suspend fun getFeed(limit: Int): GetFeedResponse
	suspend fun recordSwipe(postId: String, isLiked: Boolean, clientActionId: String? = null): RecordSwipeResponse
	suspend fun undoSwipe(postId: String, clientActionId: String? = null): RecordSwipeResponse
}
