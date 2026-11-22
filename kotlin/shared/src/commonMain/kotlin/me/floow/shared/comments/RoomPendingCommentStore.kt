package me.floow.shared.comments

import me.floow.comments.uilogic.PendingComment
import me.floow.comments.uilogic.PendingCommentStore
import me.floow.database.dao.PendingCommentEntity
import me.floow.database.dao.PendingCommentsDao

internal class RoomPendingCommentStore(private val dao: PendingCommentsDao) : PendingCommentStore {
	override suspend fun load(accountId: String, postId: String): List<PendingComment> =
		dao.load(accountId, postId).map {
			PendingComment(it.id, it.clientId, it.text, it.replyToId, it.replyText, it.createdAt)
		}

	override suspend fun save(accountId: String, postId: String, comment: PendingComment) {
		dao.save(PendingCommentEntity(accountId, postId, comment.clientId, comment.id,
			comment.text, comment.replyToId, comment.replyText, comment.createdAt))
	}

	override suspend fun remove(accountId: String, postId: String, clientId: String) =
		dao.remove(accountId, postId, clientId)
}
