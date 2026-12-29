package me.floow.domain.models

data class FeedPost(
	val post: Post,
	val reason: String,
    val impressionId: String? = null,
)

