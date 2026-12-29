package me.floow.database.dao

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert

@Entity(tableName = "pending_comments", primaryKeys = ["accountId", "postId", "clientId"])
data class PendingCommentEntity(
	val accountId: String,
	val postId: String,
	val clientId: String,
	val id: Long,
	val text: String,
	val replyToId: Long?,
	val replyText: String?,
	val createdAt: Long,
)

@Dao
interface PendingCommentsDao {
	@Query("SELECT * FROM pending_comments WHERE accountId = :accountId AND postId = :postId ORDER BY createdAt, id DESC")
	suspend fun load(accountId: String, postId: String): List<PendingCommentEntity>

	@Upsert
	suspend fun save(comment: PendingCommentEntity)

	@Query("DELETE FROM pending_comments WHERE accountId = :accountId AND postId = :postId AND clientId = :clientId")
	suspend fun remove(accountId: String, postId: String, clientId: String)
}
