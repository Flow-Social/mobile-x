package me.floow.shared.feed.uilogic

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import me.floow.domain.models.AnalysisResult
import me.floow.domain.models.Post
import me.floow.domain.models.UserProfile

data class SharedFeedItem(
    val entryId: Long,
    val post: Post,
    val recommendationReason: String? = null,
    val impressionId: String? = null,
    val restoredByActionId: String? = null,
)

sealed interface SharedFeedScreenState {
    data object Loading : SharedFeedScreenState

    data object Error : SharedFeedScreenState

    data object NoMorePosts : SharedFeedScreenState

    data class Success(
        val feedItems: List<SharedFeedItem>,
        val userProfile: UserProfile,
        val recommendationReason: String?,
        val lastSwipeInfo: String?,
        val lastAnalysisResult: AnalysisResult?,
        val canUndo: Boolean = false,
        val isLoadingNext: Boolean = false,
        val isRecordingSwipe: Boolean = false,
        val noMoreForNow: Boolean = false,
    ) : SharedFeedScreenState
}

sealed interface SharedFeedUiEffect {
    data class PlayUndoAnimation(val isLiked: Boolean) : SharedFeedUiEffect
    data object SwipeRejected : SharedFeedUiEffect
    data object GestureSaveFailed : SharedFeedUiEffect
}

interface SharedFeedOwner {
    val state: StateFlow<SharedFeedScreenState>
    val uiEffects: SharedFlow<SharedFeedUiEffect>

    fun onCardShown(entryId: Long) {}
    fun onFeedScreenVisible()
    fun onFeedScreenHidden()
    fun loadData()
    fun onSwipeLeft(entryId: Long): Job?
    fun onSwipeRight(entryId: Long): Job?
    fun onSwipeUp(entryId: Long): Job?
    fun onSwipeDown(entryId: Long): Job?
    fun undoLastSwipe()
    fun deletePost(postId: String)
    fun applyPostEdit(postId: String, description: String?, imageUrls: List<String>, category: String? = null)
    fun applyPostCommentCountDelta(postId: String, delta: Int)
    fun refreshFeed()
}
