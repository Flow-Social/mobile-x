package me.floow.chatssearch.ui

import me.floow.chatssearch.uilogic.MessageResult
import me.floow.chatssearch.uilogic.RecentUser
import me.floow.chatssearch.uilogic.SearchUsersScreenUiState
import me.floow.chatssearch.uilogic.UserSearchResult
import me.floow.domain.values.ProfileName
import me.floow.domain.values.ProfileUsername

internal object SearchUsersPreviewFixtures {

	val strings = SearchUsersStrings(
		searchFieldPlaceholder = "Поиск по пользователям...",
		recentSearchesTitle = "Недавние",
		globalSearchTitle = "Глобальный поиск",
		showMoreLabel = "Показать больше",
		showLessLabel = "Скрыть",
		messageSearchTitle = "Сообщения",
		onlineLabel = "в сети",
		offlineLabel = "не в сети",
	)

	val mockRecentUsers = listOf(
		RecentUser(name = ProfileName.create("Богдан")),
		RecentUser(name = ProfileName.create("Лера")),
		RecentUser(name = ProfileName.create("Алиса")),
		RecentUser(name = ProfileName.create("Дима")),
	)

	val mockUserResults = listOf(
		UserSearchResult(
			id = "user_1",
			name = ProfileName.create("Богдан"),
			username = ProfileUsername.create("bogdan"),
			avatarUrl = "https://images.unsplash.com/avatar-bogdan.jpg",
			isOnline = true,
		),
		UserSearchResult(
			id = "user_2",
			name = ProfileName.create("Алиса"),
			username = ProfileUsername.create("alisa"),
			avatarUrl = "https://images.unsplash.com/avatar-alisa.jpg",
			isOnline = false,
		),
		UserSearchResult(
			id = "user_3",
			name = ProfileName.create("Дима"),
			username = ProfileUsername.create("dima"),
			avatarUrl = "https://images.unsplash.com/avatar-dima.jpg",
			isOnline = true,
		),
	)

	val mockMessageResults = listOf(
		MessageResult(
			name = ProfileName.create("Богдан"),
			messageText = "Привет! Проверь превьюшки экрана поиска.",
		),
		MessageResult(
			name = ProfileName.create("Алиса"),
			messageText = "Скинула макеты в Figma, посмотри.",
		),
	)

	val mockNoSearchInput = SearchUsersScreenUiState.NoSearchInput(
		searchField = "",
		recentUsers = mockRecentUsers,
	)

	val mockHasResults = SearchUsersScreenUiState.HasResults(
		searchField = "Богдан",
		userResults = mockUserResults,
		messageResults = mockMessageResults,
	)

	val mockEmptyResults = SearchUsersScreenUiState.HasResults(
		searchField = "Никого нет",
		userResults = emptyList(),
		messageResults = emptyList(),
	)

	val mockLoading = SearchUsersScreenUiState.Loading(
		searchField = "Поиск...",
	)

	val mockFailed = SearchUsersScreenUiState.Failed(
		searchField = "Ошибка сети",
	)
}
