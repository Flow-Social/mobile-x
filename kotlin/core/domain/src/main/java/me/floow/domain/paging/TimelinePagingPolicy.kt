package me.floow.domain.paging

/**
 * One paging gate for every timeline. Repositories own cursors; screens only
 * ask this policy whether another edge request is allowed and how to advance it.
 */
object TimelinePagingPolicy {
    fun canRequest(isLoading: Boolean, hasMore: Boolean): Boolean =
        !isLoading && hasMore

    fun advanceCursor(previous: String?, incoming: String?): String? =
        incoming?.takeUnless { it.isBlank() || it == previous }
}
