package me.floow.domain.data.repos

import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.models.FeedPost

interface FeedRepository {
    suspend fun markShown(impressionId: String, shownAtMillis: Long? = null): UpdateDataResponse = UpdateDataResponse.Failure(me.floow.domain.data.FailureError.Other)
    suspend fun getNextPost(): GetDataResponse<FeedPost>
    suspend fun getNextPosts(limit: Int): GetDataResponse<List<FeedPost>> {
        val first = getNextPost()
        return when (first) {
            is GetDataResponse.Success -> {
                val list = mutableListOf(first.data)
                while (list.size < limit) {
                    val next = getNextPost()
                    if (next is GetDataResponse.Success) {
                        list.add(next.data)
                    } else {
                        break
                    }
                }
                GetDataResponse.Success(list)
            }
            is GetDataResponse.Error -> GetDataResponse.Error(first.error)
        }
    }
    suspend fun recordSwipe(postId: String, isLiked: Boolean, clientActionId: String? = null): UpdateDataResponse
    suspend fun undoSwipe(postId: String, clientActionId: String? = null): UpdateDataResponse
}
