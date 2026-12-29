package me.floow.comments.uilogic

data class PendingComment(
	val id: Long,
	val clientId: String,
	val text: String,
	val replyToId: Long?,
	val replyText: String?,
	val createdAt: Long,
)

interface PendingCommentStore {
	suspend fun load(accountId: String, postId: String): List<PendingComment>
	suspend fun save(accountId: String, postId: String, comment: PendingComment)
	suspend fun remove(accountId: String, postId: String, clientId: String)
}
