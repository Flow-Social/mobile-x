package me.floow.data.repos

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import me.floow.domain.api.UploadsApi
import me.floow.domain.api.models.CreateUploadPresignData
import me.floow.domain.api.models.CreateUploadPresignResponse
import me.floow.domain.data.GetDataError
import me.floow.domain.data.GetDataResponse
import me.floow.domain.data.repos.UploadImageData
import me.floow.domain.data.repos.UploadsRepository
import me.floow.domain.utils.Logger

class UploadsRepositoryImpl(
	private val logger: Logger,
	private val uploadsApi: UploadsApi
) : UploadsRepository {
	override suspend fun uploadImages(
		data: List<UploadImageData>,
		kind: String,
		onProgress: ((uploaded: Int, total: Int) -> Unit)?
	): GetDataResponse<List<String>> = coroutineScope {
		if (data.isEmpty()) {
			return@coroutineScope GetDataResponse.Success(emptyList())
		}

		val maxParallelUploads = 3
		val semaphore = Semaphore(maxParallelUploads)
		val progressMutex = Mutex()
		var uploadedCount = 0
		val uploadResults = data.mapIndexed { index, item ->
			async {
				semaphore.withPermit {
					val actualSize = if (!item.filePath.isNullOrBlank()) item.sizeBytes else item.bytes.size.toLong()
					if (actualSize <= 0L) return@withPermit UploadResult.Error(index = index)
					val maxItemAttempts = 3
					var lastUrl: String? = null
					for (attempt in 1..maxItemAttempts) {
						val presign = uploadsApi.createPresign(
							CreateUploadPresignData(
								fileName = item.fileName,
								contentType = item.contentType,
								sizeBytes = actualSize,
								kind = kind,
							)
						)

						if (presign !is CreateUploadPresignResponse.Success) {
							logger.d("UploadsRepositoryImpl.uploadImages", "Presign failed at index=$index attempt=$attempt")
							if (attempt < maxItemAttempts) {
								kotlinx.coroutines.delay(500L * attempt)
								continue
							}
							return@withPermit UploadResult.Error(index = index)
						}

						val localFilePath = item.filePath
						val uploaded = if (!localFilePath.isNullOrBlank()) {
							uploadsApi.uploadFilePath(
								uploadUrl = presign.uploadUrl,
								contentType = item.contentType,
								filePath = localFilePath,
							)
						} else {
							uploadsApi.uploadFile(
								uploadUrl = presign.uploadUrl,
								contentType = item.contentType,
								bytes = item.bytes,
							)
						}
						if (uploaded) {
							lastUrl = presign.fileUrl
							break
						} else {
							logger.d("UploadsRepositoryImpl.uploadImages", "Upload failed at index=$index attempt=$attempt")
							if (attempt < maxItemAttempts) {
								kotlinx.coroutines.delay(500L * attempt)
							}
						}
					}

					val fileUrl = lastUrl
					if (fileUrl == null) {
						return@withPermit UploadResult.Error(index = index)
					}

					val completed = progressMutex.withLock {
						uploadedCount += 1
						uploadedCount
					}
					onProgress?.invoke(completed, data.size)
					UploadResult.Success(index = index, url = fileUrl)
				}
			}
		}

		val resolved = uploadResults.awaitAll()
		val hasError = resolved.any { it is UploadResult.Error }
		if (hasError) {
			return@coroutineScope GetDataResponse.Error(GetDataError.Other)
		}

		val orderedUrls = resolved
			.map { it as UploadResult.Success }
			.sortedBy { it.index }
			.map { it.url }
		return@coroutineScope GetDataResponse.Success(orderedUrls)
	}
}

private sealed interface UploadResult {
	data class Success(val index: Int, val url: String) : UploadResult
	data class Error(val index: Int) : UploadResult
}
