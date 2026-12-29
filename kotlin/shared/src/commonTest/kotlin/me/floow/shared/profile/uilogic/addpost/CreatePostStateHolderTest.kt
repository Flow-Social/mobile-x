package me.floow.shared.profile.uilogic.addpost

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.floow.domain.models.PostCategories
import me.floow.shared.profile.image.LocalImageFile
import me.floow.shared.profile.image.LocalImageFileReader
import me.floow.shared.profile.image.LocalImageReadResult
import me.floow.shared.profile.ui.model.ProfilePostItem
import me.floow.shared.profile.uilogic.ProfilePost
import me.floow.shared.profile.uilogic.compose.NoOpPlatformImagePicker
import me.floow.shared.profile.uilogic.compose.PlatformPickedImage
import me.floow.shared.profile.uilogic.compose.PostCategory
import me.floow.shared.profile.uilogic.compose.PostComposerImageInput
import me.floow.shared.profile.uilogic.compose.PostComposerRepository
import me.floow.shared.profile.uilogic.compose.UploadKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CreatePostStateHolderTest {
    @Test
    fun draftRequiresContentAndPublishRequiresAnImage() = runTest {
        val repository = RecordingPostComposerRepository()
        val holder = CreatePostStateHolder(repository, NoOpPlatformImagePicker, TestImageReader, this)

        assertFalse(holder.state.value.hasDraft)
        holder.updateDescription("Фотоотчёт")
        assertTrue(holder.state.value.hasDraft)
        assertFalse(holder.state.value.canPublish)
        holder.publish()
        assertFalse(repository.submission.isCompleted)

        holder.addPickedImages(listOf(pickedImage("first")))
        assertTrue(holder.state.value.canPublish)
        holder.removeImage("first")
        assertFalse(holder.state.value.canPublish)
        assertTrue(holder.state.value.hasDraft)

        holder.updateDescription("")
        assertFalse(holder.state.value.hasDraft)
    }

    @Test
    fun createQueuesSystemCategoryWithoutLoadingTheCatalog() = runTest {
        val repository = RecordingPostComposerRepository()
        val holder = CreatePostStateHolder(repository, NoOpPlatformImagePicker, TestImageReader, this)
        holder.addPickedImages(listOf(pickedImage("first"), pickedImage("second")))
        holder.reorderImages(listOf("second", "first"))
        holder.updateDescription("  Фотоотчёт  ")
        assertTrue(holder.state.value.canPublish)
        val event = async(start = CoroutineStart.UNDISPATCHED) { holder.events.first() }

        holder.publish()

        val optimisticPost = assertIs<CreatePostStateHolder.Event.Created>(event.await()).post
        val pendingPost = repository.submission.await()
        assertEquals(PostCategories.LIFESTYLE, pendingPost.category)
        assertEquals(pendingPost.category, optimisticPost.category)
        assertEquals(pendingPost.localPostId, optimisticPost.id)
        assertEquals("Фотоотчёт", pendingPost.description)
        assertEquals(listOf("second.jpg", "first.jpg"), pendingPost.fileNames)
        assertEquals(0, repository.catalogReads)
        assertFalse(holder.state.value.hasDraft)
        assertFalse(holder.state.value.canPublish)
    }
}

class EditPostStateHolderTest {
    @Test
    fun editingPostTextDoesNotChangeTheExistingCategoryOrLoadTheCatalog() = runTest {
        val original = ProfilePost(
            id = "42",
            description = "Исходный текст",
            imageVariants = emptyList(),
            imageUrls = listOf("https://example.test/photo.jpg"),
            likesCount = 0,
            commentsCount = 0,
            category = PostCategories.ART,
        )
        val repository = RecordingPostComposerRepository(storedEditPost = original)
        val holder = EditPostStateHolder(
            initialPost = ProfilePostItem(
                id = original.id,
                description = original.description,
                viewerUrls = original.imageUrls,
                previewUrls = original.imageUrls,
                likesCount = 0,
                commentsCount = 0,
                category = original.category,
            ),
            repository = repository,
            imagePicker = NoOpPlatformImagePicker,
            imageFileReader = TestImageReader,
            scope = this,
        )

        assertFalse(holder.state.value.canPublish)
        holder.save()
        testScheduler.runCurrent()
        assertFalse(repository.edit.isCompleted)

        holder.updateDescription("  Новый текст  ")
        assertTrue(holder.state.value.canPublish)
        val events = async(start = CoroutineStart.UNDISPATCHED) { holder.events.take(2).toList() }
        holder.save()

        val edit = repository.edit.await()
        assertNull(edit.categoryOverride)
        assertEquals(original.imageUrls, edit.remoteUrls)
        assertEquals("Новый текст", edit.description)
        val (optimistic, saved) = events.await()
        assertEquals(original.category, assertIs<EditPostStateHolder.Event.OptimisticApplied>(optimistic).post.category)
        assertEquals(original.category, assertIs<EditPostStateHolder.Event.Saved>(saved).post.category)
        assertEquals(0, repository.catalogReads)
    }
}

private fun pickedImage(id: String) = PlatformPickedImage(
    id = id,
    name = "$id.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 1,
    previewUri = "file:///$id.jpg",
)

private object TestImageReader : LocalImageFileReader {
    override suspend fun read(uriString: String) = LocalImageFile(
        fileName = "$uriString.jpg",
        contentType = "image/jpeg",
        sizeBytes = 1,
        bytes = byteArrayOf(0),
    )

    override suspend fun readAvatar(uriString: String): LocalImageReadResult = error("Unexpected avatar")

    override suspend fun readBackground(uriString: String): LocalImageReadResult = error("Unexpected background")
}

private class RecordingPostComposerRepository(
    private val storedEditPost: ProfilePost? = null,
) : PostComposerRepository {
    data class PendingPost(
        val description: String?,
        val fileNames: List<String>,
        val category: String,
        val localPostId: String?,
    )

    data class EditedPost(
        val description: String?,
        val remoteUrls: List<String>,
        val categoryOverride: String?,
    )

    val submission = CompletableDeferred<PendingPost>()
    val edit = CompletableDeferred<EditedPost>()
    var catalogReads = 0
        private set

    override suspend fun loadCategories(): Result<List<PostCategory>> {
        catalogReads++
        return Result.failure(IllegalStateException("Catalog unavailable"))
    }

    override suspend fun createPost(
        description: String?,
        images: List<PostComposerImageInput>,
        categoryCode: String,
        localPostId: String?,
    ): Result<ProfilePost> {
        submission.complete(PendingPost(description, images.map { requireNotNull(it.localFile).fileName }, categoryCode, localPostId))
        return Result.failure(IllegalStateException("Fake repository does not publish"))
    }

    override suspend fun uploadImages(
        files: List<LocalImageFile>,
        kind: UploadKind,
        onProgress: (uploaded: Int, total: Int) -> Unit,
    ): Result<List<String>> = error("Unexpected upload")

    override suspend fun updatePost(
        postId: String,
        description: String?,
        images: List<PostComposerImageInput>,
        categoryCode: String?,
    ): Result<ProfilePost> {
        val stored = checkNotNull(storedEditPost).also { check(it.id == postId) }
        val remoteUrls = images.map { requireNotNull(it.remoteUrl) }
        edit.complete(EditedPost(description, remoteUrls, categoryCode))
        return Result.success(
            stored.copy(
                description = description,
                imageUrls = remoteUrls,
                category = categoryCode ?: stored.category,
            )
        )
    }
}
