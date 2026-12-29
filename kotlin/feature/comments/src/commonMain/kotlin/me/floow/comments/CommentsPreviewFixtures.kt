package me.floow.comments

import me.floow.uikit.chat.model.ChatMessageDeliveryStatus
import me.floow.uikit.chat.model.ChatScreenUiState
import me.floow.uikit.chat.model.DatedChatMessages
import me.floow.uikit.chat.model.MessageFieldReply
import me.floow.uikit.chat.model.PrimaryInMessage
import me.floow.uikit.chat.model.ReplyInMessage

internal object CommentsPreviewFixtures {

	val mockComments = listOf(
		PrimaryInMessage(
			id = 1L,
			uiKey = "comment_1",
			messageText = "Отличный пост! Когда релиз?",
			createdAtMillis = 1711200000000L,
			authorName = "Богдан",
			authorUsername = "bogdan",
			authorAvatarUrl = "https://images.unsplash.com/avatar-bogdan.jpg",
			deliveryStatus = ChatMessageDeliveryStatus.SENT,
			isPinned = false,
		),
		ReplyInMessage(
			id = 2L,
			uiKey = "comment_2",
			messageText = "Всё уже на финишной прямой, сейчас закрываем превьюхи.",
			createdAtMillis = 1711200060000L,
			authorName = "Лера",
			authorUsername = "lerochka",
			authorAvatarUrl = "https://images.unsplash.com/avatar-lera.jpg",
			replyMessageId = 1L,
			replyMessageText = "Отличный пост! Когда релиз?",
			deliveryStatus = ChatMessageDeliveryStatus.SENT,
			isPinned = false,
		),
	)

	val mockDatedComments = listOf(
		DatedChatMessages(
			dayStartMillis = 1711200000000L,
			messages = mockComments,
		)
	)

	val mockCommentsStateHasData = ChatScreenUiState.HasData(
		messages = mockDatedComments,
		chatInterlocutorId = "post_author",
		chatInterlocutorAvatarUrl = null,
		messageFieldValue = "Спасибо за фидбек!",
		chatInterlocutorName = "Комментарии",
		messageFieldReply = MessageFieldReply(
			replyId = 1L,
			replyAuthorName = "Богдан",
			replyMessageText = "Отличный пост! Когда релиз?",
		),
	)

	val mockCommentsStateNoMessages = ChatScreenUiState.NoMessages(
		chatInterlocutorId = "",
		chatInterlocutorAvatarUrl = null,
		messageFieldValue = "",
		chatInterlocutorName = "Комментарии",
		messageFieldReply = null,
	)

	val mockCommentsStateLoading = ChatScreenUiState.Loading(
		chatInterlocutorId = "",
		chatInterlocutorAvatarUrl = null,
		messageFieldValue = "",
		chatInterlocutorName = "Комментарии",
		messageFieldReply = null,
	)

	val mockCommentsStateError = ChatScreenUiState.Error(
		chatInterlocutorId = "",
		chatInterlocutorAvatarUrl = null,
		messageFieldValue = "",
		chatInterlocutorName = "Комментарии",
		messageFieldReply = null,
	)
}
