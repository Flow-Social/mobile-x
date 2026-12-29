package me.floow.chatssearch.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import me.floow.chatssearch.ui.components.SearchUsersScreenTopBar
import me.floow.chatssearch.ui.states.LoadingState
import me.floow.chatssearch.ui.states.NoSearchInputState
import me.floow.chatssearch.ui.states.SearchResultsState
import me.floow.chatssearch.uilogic.SearchUsersScreenUiState
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
public fun SearchUsersContent(
	state: SearchUsersScreenUiState,
	modifier: Modifier = Modifier,
	onBackClick: () -> Unit = {},
	onUserPick: (String) -> Unit = {},
	onSearchFieldUpdate: (String) -> Unit = {},
	onRetry: () -> Unit = {},
	strings: SearchUsersStrings = SearchUsersPreviewFixtures.strings,
) {
	SearchUsersScreen(
		onBackClick = onBackClick,
		onUserPick = onUserPick,
		onSearchFieldUpdate = onSearchFieldUpdate,
		onRetry = onRetry,
		state = state,
		strings = strings,
		modifier = modifier,
	)
}

@Preview
@Composable
private fun SearchUsersContentResultsPreview() {
	FlowPreview(darkTheme = false) {
		SearchUsersContent(
			state = SearchUsersPreviewFixtures.mockHasResults,
		)
	}
}

@Preview
@Composable
private fun SearchUsersContentResultsDarkPreview() {
	FlowPreview(darkTheme = true) {
		SearchUsersContent(
			state = SearchUsersPreviewFixtures.mockHasResults,
		)
	}
}

@Preview
@Composable
private fun SearchUsersContentRecentPreview() {
	FlowPreview(darkTheme = false) {
		SearchUsersContent(
			state = SearchUsersPreviewFixtures.mockNoSearchInput,
		)
	}
}

@Preview
@Composable
private fun SearchUsersContentLoadingPreview() {
	FlowPreview(darkTheme = false) {
		SearchUsersContent(
			state = SearchUsersPreviewFixtures.mockLoading,
		)
	}
}

@Preview
@Composable
private fun SearchUsersContentEmptyPreview() {
	FlowPreview(darkTheme = true) {
		SearchUsersContent(
			state = SearchUsersPreviewFixtures.mockEmptyResults,
		)
	}
}

@Composable
internal fun SearchUsersScreen(
	onBackClick: () -> Unit,
	onUserPick: (String) -> Unit,
	onSearchFieldUpdate: (String) -> Unit,
	onRetry: () -> Unit,
	state: SearchUsersScreenUiState,
	strings: SearchUsersStrings,
	modifier: Modifier = Modifier
) {
	Scaffold(
		topBar = {
			SearchUsersScreenTopBar(
				onBackClick = onBackClick,
				searchFieldValue = state.searchField,
				onSearchFieldUpdate = onSearchFieldUpdate,
				placeholder = strings.searchFieldPlaceholder,
				modifier = Modifier.statusBarsPadding()
			)
		},
		contentWindowInsets = WindowInsets(0.dp),
		modifier = modifier,
	) { innerPadding ->
		val contentModifier = Modifier
			.fillMaxSize()
			.padding(innerPadding)
			.navigationBarsPadding()

		when (state) {
			is SearchUsersScreenUiState.Loading -> {
				LoadingState(modifier = contentModifier)
			}
			is SearchUsersScreenUiState.Failed -> {
				Box(contentModifier, contentAlignment = Alignment.Center) {
					TextButton(onClick = onRetry) { Text("Повторить поиск") }
				}
			}

			is SearchUsersScreenUiState.NoSearchInput -> {
				NoSearchInputState(
					state = state,
					recentSearchesTitle = strings.recentSearchesTitle,
					modifier = contentModifier
				)
			}

			is SearchUsersScreenUiState.HasResults -> {
				SearchResultsState(
					state = state,
					strings = strings,
					onUserClick = { onUserPick(it.id) },
					modifier = contentModifier
				)
			}
		}
	}
}
