package me.floow.shared.chats.data

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

import me.floow.domain.models.UserNotificationsPage
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.NotificationsRealtimeRepository
import me.floow.domain.data.repos.NotificationsRepository
import me.floow.domain.data.repos.NotificationsReadCursorStore
import me.floow.shared.chats.model.ChatOpenMode
import me.floow.shared.chats.model.RepliesThreadItemModel
import me.floow.shared.chats.uilogic.replies.RepliesRepository
import me.floow.shared.chats.uilogic.replies.RepliesScreenData

class AndroidRepliesRepository(
	private val notificationsRealtimeRepository: NotificationsRealtimeRepository,
	private val notificationsRepository: NotificationsRepository,
	private val notificationsReadCursorStore: NotificationsReadCursorStore,
) : RepliesRepository {
	override suspend fun load(
		openMode: ChatOpenMode,
		anchorSeq: Long?,
	): Result<RepliesScreenData> = runCatching {
		notificationsRealtimeRepository.start()
		notificationsRealtimeRepository.refresh()
		screenData(notificationsRealtimeRepository.repliesState.value.page)
	}

	override fun observe() = notificationsRealtimeRepository.repliesState
		.map { it.page }
		.distinctUntilChanged()
		.map { screenData(it) }

	private suspend fun screenData(page: UserNotificationsPage): RepliesScreenData {
			val localReadSeq = notificationsReadCursorStore.getLocalLastReadSeq(REPLIES_CHANNEL)
			val storedOpenAnchorSeq = notificationsReadCursorStore.getOpenAnchorSeq(REPLIES_CHANNEL)
			return RepliesScreenData(
				items = page.items
					.sortedWith(compareBy({ it.createdAt }, { it.seq }))
				.map { notification ->
					RepliesThreadItemModel(
						messageId = notification.seq,
						actorUserId = notification.actor.id,
						actorDisplayName = notification.actor.name
							?: notification.actor.username
							?: notification.actor.id,
						actorAvatarUrl = notification.actor.avatarUrl,
						text = notification.commentText?.takeIf(String::isNotBlank)
							?: notification.replyToCommentText?.takeIf(String::isNotBlank)
							?: notification.body.ifBlank { notification.title },
						createdAtMillis = notification.createdAt,
						targetPostId = notification.postId,
						targetCommentId = notification.commentId,
						targetReplyToCommentId = notification.replyToCommentId,
						threadId = notification.threadId,
						isUnread = !notification.isRead,
					)
					},
				unreadCount = page.unreadCount.coerceAtLeast(0),
				serverReadUpToSeq = page.lastReadSeq,
				localReadUpToSeq = localReadSeq,
				storedOpenAnchorSeq = storedOpenAnchorSeq,
				canLoadOlder = page.nextCursor != null,
			)
		}

	override suspend fun loadOlder(): Boolean = notificationsRealtimeRepository.loadOlderReplies()

	override fun releaseOlder() = notificationsRealtimeRepository.releaseOlderReplies()

	override suspend fun markReadUpTo(seq: Long): Result<Unit> = runCatching {
		if (seq <= 0L) return@runCatching
		notificationsRealtimeRepository.withAccountWork {
			notificationsReadCursorStore.setLocalLastReadSeq(REPLIES_CHANNEL, seq)
			notificationsReadCursorStore.enqueueReadUpTo(REPLIES_CHANNEL, seq)
			notificationsRealtimeRepository.applyLocalReadState(seq)
		}
	}

	override suspend fun setOpenAnchorSeq(seq: Long): Result<Unit> = runCatching {
		if (seq > 0L) notificationsRealtimeRepository.withAccountWork {
			notificationsReadCursorStore.setOpenAnchorSeq(REPLIES_CHANNEL, seq)
		}
	}

	override suspend fun markAllRead(): Result<Unit> = runCatching {
		notificationsRealtimeRepository.withAccountWork {
			val response = notificationsRepository.markAllNotificationsRead(channel = REPLIES_CHANNEL)
			notificationsRealtimeRepository.ensureAccountCurrent()
			when (response) {
				is UpdateDataResponse.Success -> {
					val maxSeq = notificationsRealtimeRepository.repliesState.value.page.maxSeq
					if (maxSeq > 0L) {
						notificationsReadCursorStore.setLocalLastReadSeq(REPLIES_CHANNEL, maxSeq)
						notificationsRealtimeRepository.applyLocalReadState(maxSeq)
					}
					notificationsRealtimeRepository.refresh()
				}
				is UpdateDataResponse.Failure -> error("failed to mark replies as read")
			}
		}
	}

	private companion object {
		const val REPLIES_CHANNEL = "replies"
	}
}
