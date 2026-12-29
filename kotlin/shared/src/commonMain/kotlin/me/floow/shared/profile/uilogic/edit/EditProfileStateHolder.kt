package me.floow.shared.profile.uilogic.edit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import me.floow.shared.media.pipeline.deletePreparedTempFile
import me.floow.shared.profile.image.LocalImageFileReader
import me.floow.shared.profile.image.LocalImageReadError
import me.floow.shared.profile.image.LocalImageReadResult
import me.floow.shared.profile.ui.edit.EditProfileState
import me.floow.shared.profile.uilogic.compose.PlatformImagePicker
import me.floow.shared.profile.uilogic.compose.PostComposerRepository
import me.floow.shared.profile.uilogic.compose.UploadKind
import me.floow.uikit.util.state.ValidatedField
import me.floow.uikit.util.state.ValidationErrorType

data class EditProfileOverlayData(
    val name: String,
    val username: String,
    val bio: String,
    val avatarUrl: String?,
    val avatarThumb: String? = null,
    val backgroundUrl: String?,
    val backgroundThumb: String? = null,
)

private data class EditProfileInternalState(
    val name: ValidatedField = ValidatedField.Valid(""),
    val username: ValidatedField = ValidatedField.Valid(""),
    val bio: ValidatedField = ValidatedField.Valid(""),
    val avatarPreviewUri: String? = null,
    val avatarHandleId: String? = null,
    val stagedAvatarUrl: String? = null,
    val avatarRemoteUrl: String? = null,
    val avatarThumb: String? = null,
    val avatarErrorMessage: String? = null,
    val backgroundPreviewUri: String? = null,
    val backgroundHandleId: String? = null,
    val stagedBackgroundUrl: String? = null,
    val backgroundRemoteUrl: String? = null,
    val backgroundThumb: String? = null,
    val backgroundErrorMessage: String? = null,
    val isSubmitting: Boolean = false,
)

class EditProfileStateHolder(
    initialData: EditProfileOverlayData,
    private val repository: ProfileEditorRepository,
    private val imagePicker: PlatformImagePicker,
    private val imageFileReader: LocalImageFileReader,
    private val uploadsRepository: PostComposerRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    sealed interface Event {
        data class Saved(val profile: UpdatedProfileData) : Event
        data class ShowMessage(val message: String) : Event
    }

    private val original = initialData
    private var confirmedText: Triple<String, String, String>? = null
    private val _internalState = MutableStateFlow(
        EditProfileInternalState(
            name = ValidatedField.Valid(initialData.name),
            username = ValidatedField.Valid(initialData.username),
            bio = ValidatedField.Valid(initialData.bio),
            avatarRemoteUrl = initialData.avatarUrl,
            avatarThumb = initialData.avatarThumb,
            backgroundRemoteUrl = initialData.backgroundUrl,
            backgroundThumb = initialData.backgroundThumb,
        )
    )
    private val _state = MutableStateFlow(_internalState.value.toUiState())
    val state: StateFlow<EditProfileState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<Event>()
    val events: SharedFlow<Event> = _events.asSharedFlow()

    fun updateName(value: String) {
        if (_internalState.value.isSubmitting) return
        _internalState.update { it.copy(name = validateName(value)) }
        syncState()
    }

    private var usernameCheck: kotlinx.coroutines.Job? = null

    fun updateUsername(value: String) {
        if (_internalState.value.isSubmitting) return
        usernameCheck?.cancel()
        val field = validateUsername(value)
        _internalState.update { it.copy(username = field) }
        syncState()
        if (field !is ValidatedField.Valid || value == (confirmedText?.second ?: original.username)) return
        usernameCheck = scope.launch {
            kotlinx.coroutines.delay(320)
            val available = repository.checkUsernameAvailability(value)
            if (!available && isActive) {
                _internalState.update {
                    if (it.username != field || it.isSubmitting) it
                    else it.copy(username = ValidatedField.Invalid(value, ValidationErrorType.UsernameAlreadyExists))
                }
                syncState()
            }
        }
    }

    fun updateBio(value: String) {
        if (_internalState.value.isSubmitting) return
        _internalState.update { it.copy(bio = validateBio(value)) }
        syncState()
    }

    fun setAvatar(uri: String) {
        if (_internalState.value.isSubmitting) return
        _internalState.update {
            it.copy(
                avatarHandleId = uri,
                stagedAvatarUrl = null,
                avatarPreviewUri = uri,
                avatarErrorMessage = null,
            )
        }
        syncState()
    }

    fun setBackground(uri: String) {
        if (_internalState.value.isSubmitting) return
        _internalState.update {
            it.copy(
                backgroundHandleId = uri,
                stagedBackgroundUrl = null,
                backgroundPreviewUri = uri,
                backgroundErrorMessage = null,
            )
        }
        syncState()
    }

    fun pickAvatar() {
        scope.launch {
            val picked = imagePicker.pickSingleImage() ?: return@launch
            setAvatar(picked.previewUri.ifBlank { picked.id })
        }
    }

    fun pickBackground() {
        scope.launch {
            val picked = imagePicker.pickSingleImage() ?: return@launch
            setBackground(picked.previewUri.ifBlank { picked.id })
        }
    }

    fun save() {
        val snapshot = _internalState.value
        if (snapshot.isSubmitting || snapshot.name is ValidatedField.Invalid || snapshot.username is ValidatedField.Invalid || snapshot.bio is ValidatedField.Invalid) {
            return
        }
        if (!_internalState.compareAndSet(snapshot, snapshot.copy(isSubmitting = true))) return
        usernameCheck?.cancel()
        syncState()
        scope.launch {
            try {
                val text = Triple(snapshot.name.value.trim(), snapshot.username.value.trim(), snapshot.bio.value.trim())
                if (confirmedText != text) {
                    repository.updateProfile(text.first, text.second, text.third).onFailure {
                        failSave("Не удалось сохранить профиль")
                        return@launch
                    }
                    confirmedText = text
                }

                val avatarFailed = !saveMedia(UploadKind.Avatar, snapshot.avatarHandleId, snapshot.stagedAvatarUrl)
                val backgroundFailed = !saveMedia(UploadKind.Background, snapshot.backgroundHandleId, snapshot.stagedBackgroundUrl)
                _internalState.update { it.copy(isSubmitting = false) }
                syncState()
                if (avatarFailed || backgroundFailed) {
                    val failed = when {
                        avatarFailed && backgroundFailed -> "аватар и фон не обновлены"
                        avatarFailed -> "аватар не обновлён"
                        else -> "фон не обновлён"
                    }
                    _events.emit(Event.ShowMessage("Профиль сохранён, но $failed"))
                    return@launch
                }
                val saved = _internalState.value
                _events.emit(Event.Saved(UpdatedProfileData(
                    name = text.first,
                    username = text.second,
                    bio = text.third,
                    avatarUrl = saved.avatarRemoteUrl,
                    backgroundUrl = saved.backgroundRemoteUrl,
                )))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failSave("Не удалось сохранить профиль")
            }
        }
    }

    private suspend fun saveMedia(kind: UploadKind, handleId: String?, previousUpload: String?): Boolean {
        if (handleId == null) return true
        val avatar = kind == UploadKind.Avatar
        fun mediaError(message: String): Boolean {
            _internalState.update { if (avatar) it.copy(avatarErrorMessage = message) else it.copy(backgroundErrorMessage = message) }
            syncState()
            return false
        }

        val url = previousUpload ?: run {
            val result = if (avatar) imageFileReader.readAvatar(handleId) else imageFileReader.readBackground(handleId)
            val file = when (result) {
                is LocalImageReadResult.Success -> result.file
                is LocalImageReadResult.Failure -> return mediaError(result.error.toProfileImageMessage(kind))
            }
            val uploaded = try {
                uploadsRepository.uploadImages(files = listOf(file), kind = kind, onProgress = { _, _ -> }).getOrNull()?.firstOrNull()
            } finally {
                file.filePath?.let(::deletePreparedTempFile)
            }
            if (uploaded.isNullOrBlank()) return mediaError("Не удалось загрузить изображение")
            // Reuse the same immutable URL after an unknown PATCH outcome instead
            // of uploading a new object (which would denote a different operation).
            _internalState.update { if (avatar) it.copy(stagedAvatarUrl = uploaded) else it.copy(stagedBackgroundUrl = uploaded) }
            uploaded
        }

        val applied = repository.applyProfileMedia(if (avatar) "avatar" else "background", url).getOrElse {
            return mediaError(if (avatar) "Не удалось обновить аватар" else "Не удалось обновить фон")
        }
        _internalState.update {
            if (avatar) it.copy(
                avatarRemoteUrl = applied.url, avatarHandleId = null, stagedAvatarUrl = null,
                avatarPreviewUri = null, avatarThumb = applied.thumb, avatarErrorMessage = null,
            ) else it.copy(
                backgroundRemoteUrl = applied.url, backgroundHandleId = null, stagedBackgroundUrl = null,
                backgroundPreviewUri = null, backgroundThumb = applied.thumb, backgroundErrorMessage = null,
            )
        }
        syncState()
        return true
    }

    private suspend fun failSave(message: String) {
        _internalState.update { it.copy(isSubmitting = false) }
        syncState()
        _events.emit(Event.ShowMessage(message))
    }

    private fun syncState() {
        _state.value = _internalState.value.toUiState()
    }
}

private fun LocalImageReadError.toProfileImageMessage(kind: UploadKind): String {
    return when (kind) {
        UploadKind.Post -> "Не удалось прочитать выбранное изображение"
        UploadKind.Avatar -> when (this) {
            LocalImageReadError.UNSUPPORTED_TYPE -> "Поддерживаются JPG, PNG, WEBP, HEIC, HEIF и GIF"
            LocalImageReadError.FILE_TOO_LARGE -> "Файл слишком большой. Лимит для аватарки: 1 МБ"
            LocalImageReadError.CORRUPTED_IMAGE -> "Не удалось обработать изображение. Выбери другой файл"
        }
        UploadKind.Background -> when (this) {
            LocalImageReadError.UNSUPPORTED_TYPE -> "Поддерживаются JPG, PNG, WEBP, HEIC и HEIF"
            LocalImageReadError.FILE_TOO_LARGE -> "Файл слишком большой. Лимит для фона: 2 МБ"
            LocalImageReadError.CORRUPTED_IMAGE -> "Не удалось обработать изображение. Выбери другой файл"
        }
    }
}

private fun EditProfileInternalState.toUiState(): EditProfileState {
    return EditProfileState.Edit(
        name = name,
        username = username,
        bio = bio,
        avatarPreviewUri = avatarPreviewUri,
        avatarRemoteUrl = avatarRemoteUrl,
        avatarThumb = if (avatarPreviewUri != null) null else avatarThumb,
        avatarErrorMessage = avatarErrorMessage,
        backgroundPreviewUri = backgroundPreviewUri,
        backgroundRemoteUrl = backgroundRemoteUrl,
        backgroundThumb = if (backgroundPreviewUri != null) null else backgroundThumb,
        backgroundErrorMessage = backgroundErrorMessage,
        isSubmitting = isSubmitting,
    )
}

private fun validateName(value: String): ValidatedField {
    return when {
        value.isBlank() -> ValidatedField.Invalid(value, ValidationErrorType.ShouldNotBeEmpty)
        value.length > 32 -> ValidatedField.Invalid(value, ValidationErrorType.TextTooLong)
        value.contains(Regex("[<>&\"']")) -> ValidatedField.Invalid(value, ValidationErrorType.Other)
        else -> ValidatedField.Valid(value)
    }
}

private fun validateUsername(value: String): ValidatedField {
    return when {
        value.isBlank() -> ValidatedField.Invalid(value, ValidationErrorType.ShouldNotBeEmpty)
        value.length > 32 -> ValidatedField.Invalid(value, ValidationErrorType.TextTooLong)
        value.length < 3 -> ValidatedField.Invalid(value, ValidationErrorType.Other)
        !value.matches(Regex("^[a-zA-Z0-9_]+$")) -> ValidatedField.Invalid(value, ValidationErrorType.Other)
        else -> ValidatedField.Valid(value)
    }
}

private fun validateBio(value: String): ValidatedField {
    return if (value.length > 140) {
        ValidatedField.Invalid(value, ValidationErrorType.TextTooLong)
    } else {
        ValidatedField.Valid(value)
    }
}
