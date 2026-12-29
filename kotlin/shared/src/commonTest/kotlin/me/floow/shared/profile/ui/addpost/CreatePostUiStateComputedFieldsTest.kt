package me.floow.shared.profile.ui.addpost

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CreatePostUiStateComputedFieldsTest {
    @Test
    fun computedFields_reflectSelectedImages() {
        val uiState = CreatePostUiState(
            description = "",
            selectedImages = listOf(
                CreatePostImageItem(id = "1", uri = "content://image/1")
            ),
            isPublishing = false,
            publishingStage = null,
            uploadProgress = 0,
            uploadTotal = 0,
            errorMessage = null,
            canPublish = true
        )

        assertTrue(uiState.hasImages)
        assertTrue(uiState.canAddMoreImages)
    }

    @Test
    fun hasDraft_falseWhenAllFieldsEmpty() {
        val uiState = CreatePostUiState(
            description = "",
            selectedImages = emptyList(),
            isPublishing = false,
            publishingStage = null,
            uploadProgress = 0,
            uploadTotal = 0,
            errorMessage = null,
            canPublish = false
        )

        assertFalse(uiState.hasDraft)
    }
}
