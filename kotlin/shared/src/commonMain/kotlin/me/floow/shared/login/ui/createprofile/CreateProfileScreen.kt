package me.floow.shared.login.ui.createprofile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import flow.shared.generated.resources.Res
import flow.shared.generated.resources.create_profile_finish_hint
import flow.shared.generated.resources.create_profile_title
import flow.shared.generated.resources.done_icon
import flow.shared.generated.resources.edit_profile_sheet_save
import me.floow.shared.login.uilogic.createprofile.CreateProfileState
import me.floow.shared.profile.ui.edit.SharedProfileDetailsFields
import me.floow.uikit.components.loading.FlowLoadingIndicator
import me.floow.uikit.components.buttons.WideOutlinedIconButton
import me.floow.uikit.components.topbar.TitleTopBarWithActionButton
import me.floow.uikit.theme.LocalTypography
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.runtime.remember
import me.floow.uikit.util.state.ValidatedField
import me.floow.uikit.util.FlowPreview
import me.floow.uikit.util.Preview

@Composable
fun CreateProfileContent(
    state: CreateProfileState,
    onNameChange: (String) -> Unit = {},
    onUsernameChange: (String) -> Unit = {},
    onBiographyChange: (String) -> Unit = {},
    onDoneClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    CreateProfileScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        onNameChange = onNameChange,
        onUsernameChange = onUsernameChange,
        onBiographyChange = onBiographyChange,
        onDoneClick = onDoneClick,
        modifier = modifier,
    )
}

@Preview
@Composable
private fun CreateProfileContentEmptyPreview() {
    FlowPreview(darkTheme = false) {
        CreateProfileContent(
            state = CreateProfileState.Edit(),
        )
    }
}

@Preview
@Composable
private fun CreateProfileContentFilledDarkPreview() {
    FlowPreview(darkTheme = true) {
        CreateProfileContent(
            state = CreateProfileState.Edit(
                name = ValidatedField.Valid("Богдан"),
                username = ValidatedField.Valid("bogdan"),
                bio = ValidatedField.Valid("Flow iOS + Android"),
            ),
        )
    }
}

@Preview
@Composable
private fun CreateProfileContentUploadingPreview() {
    FlowPreview(darkTheme = true) {
        CreateProfileContent(
            state = CreateProfileState.Uploading,
        )
    }
}

@Composable
fun CreateProfileScreen(
    state: CreateProfileState,
    snackbarHostState: SnackbarHostState,
    onNameChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onBiographyChange: (String) -> Unit,
    onDoneClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val editState = state as? CreateProfileState.Edit
    Scaffold(
        topBar = {
            TitleTopBarWithActionButton(
                titleText = stringResource(Res.string.create_profile_title),
                actionButton = {
                    if (state !is CreateProfileState.Uploading) {
                        WideOutlinedIconButton(onClick = onDoneClick, buttonWidth = 60.dp) {
                            Icon(
                                painter = painterResource(Res.drawable.done_icon),
                                contentDescription = stringResource(Res.string.edit_profile_sheet_save),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
        ) {
            if (editState != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    SharedProfileDetailsFields(
                        name = editState.name,
                        username = editState.username,
                        bio = editState.bio,
                        onNameChange = onNameChange,
                        onUsernameChange = onUsernameChange,
                        onBiographyChange = onBiographyChange,
                        modifier = Modifier.fillMaxWidth(),
                        beforeFieldsContent = {
                            Text(
                                text = stringResource(Res.string.create_profile_finish_hint),
                                style = LocalTypography.current.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            if (state is CreateProfileState.Uploading) {
                FlowLoadingIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}
