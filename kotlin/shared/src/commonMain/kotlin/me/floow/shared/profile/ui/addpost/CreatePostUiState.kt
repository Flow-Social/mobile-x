package me.floow.shared.profile.ui.addpost

import androidx.compose.runtime.Immutable

@Immutable
data class CreatePostImageItem(
    val id: String,
    val uri: String,
    val isLocalReplacement: Boolean = false,
)

@Immutable
data class CreatePostUiState(
    val description: String,
    val selectedImages: List<CreatePostImageItem>,
    val isPublishing: Boolean,
    val publishingStage: String?,
    val uploadProgress: Int,
    val uploadTotal: Int,
    val errorMessage: String?,
    val canPublish: Boolean,
    val maxImages: Int = 4,
    val hasManualUrlsInDraft: Boolean = false,
) {
    val hasImages: Boolean
        get() = selectedImages.isNotEmpty()

    val canAddMoreImages: Boolean
        get() = selectedImages.size < maxImages

    val hasDraft: Boolean
        get() = description.isNotBlank() || hasImages || hasManualUrlsInDraft
}
