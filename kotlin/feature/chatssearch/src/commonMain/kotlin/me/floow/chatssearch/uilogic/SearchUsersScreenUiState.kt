package me.floow.chatssearch.uilogic

import me.floow.domain.values.ProfileName
import me.floow.domain.values.ProfileUsername

data class UserSearchResult(
	val id: String,
	val name: ProfileName,
	val username: ProfileUsername,
	val avatarUrl: String?,
	val avatarThumb: String? = null,
	val isOnline: Boolean
)

data class RecentUser(
	val name: ProfileName,
)

data class MessageResult(
	val name: ProfileName,
	val messageText: String,
)

interface SearchUsersScreenUiState {
	val searchField: String

	data class Loading(override val searchField: String) : SearchUsersScreenUiState
	data class Failed(override val searchField: String) : SearchUsersScreenUiState

	data class NoSearchInput(
		override val searchField: String,
		val recentUsers: List<RecentUser>
	) : SearchUsersScreenUiState

	data class HasResults(
		override val searchField: String,
		val userResults: List<UserSearchResult>,
		val messageResults: List<MessageResult>
	) : SearchUsersScreenUiState
}
