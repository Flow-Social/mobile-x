package me.floow.shared.profile.uilogic.edit

import kotlinx.coroutines.CancellationException
import me.floow.domain.api.models.AppliedProfileMedia
import me.floow.domain.api.models.EditProfileData
import me.floow.domain.cache.ProfileLocalStore
import me.floow.domain.cache.UsernameToIdCache
import me.floow.domain.data.UpdateDataResponse
import me.floow.domain.data.repos.ProfileRepository
import me.floow.domain.models.PublicProfile
import me.floow.domain.values.ProfileDescription
import me.floow.domain.values.ProfileName
import me.floow.domain.values.ProfileUsername
import me.floow.domain.values.util.ValueValidationResult
import me.floow.shared.profile.uilogic.SELF_PROFILE_CACHE_KEY
import me.floow.domain.api.AuthApi
import me.floow.domain.api.models.CompleteGoogleRegistrationResult
import me.floow.domain.auth.AccountWork
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.utils.currentTimeMillis
import me.floow.shared.profile.uilogic.upsertSelfProfileCache

class AndroidProfileEditorRepository(
    private val profileRepository: ProfileRepository,
    private val profileLocalStore: ProfileLocalStore,
    private val usernameToIdCache: UsernameToIdCache,
    private val authenticationManager: AuthenticationManager,
    private val authApi: AuthApi,
    private val accountWork: AccountWork = AccountWork(authenticationManager),
) : ProfileEditorRepository {
    override suspend fun checkUsernameAvailability(username: String): Boolean {
        return profileRepository.checkUsername(username)
    }

    override suspend fun updateProfile(
        name: String,
        username: String,
        bio: String,
    ): Result<Unit> {
        val validatedName = when (val result = ProfileName.createWithValidation(name)) {
            is ValueValidationResult.Valid -> result.value
            is ValueValidationResult.Invalid -> return Result.failure(IllegalArgumentException("Invalid profile name"))
            else -> return Result.failure(IllegalArgumentException("Invalid profile name"))
        }
        val validatedUsername = when (val result = ProfileUsername.createWithValidation(username)) {
            is ValueValidationResult.Valid -> result.value
            is ValueValidationResult.Invalid -> return Result.failure(IllegalArgumentException("Invalid profile username"))
            else -> return Result.failure(IllegalArgumentException("Invalid profile username"))
        }
        val validatedDescription = when (val result = ProfileDescription.createWithValidation(bio)) {
            is ValueValidationResult.Valid -> result.value
            is ValueValidationResult.Invalid -> return Result.failure(IllegalArgumentException("Invalid profile bio"))
            else -> return Result.failure(IllegalArgumentException("Invalid profile bio"))
        }

        val editProfileData = EditProfileData(
            name = validatedName,
            username = validatedUsername,
            description = validatedDescription,
        )

        if (authenticationManager.hasPendingRegistration()) {
            val pendingToken = authenticationManager.getPendingRegistrationTokenOrNull()
                ?: return Result.failure(IllegalStateException("Missing pending registration token"))

            return when (val result = authApi.completeGoogleRegistration(pendingToken, editProfileData)) {
                is CompleteGoogleRegistrationResult.Success -> {
                    try {
                        if (!authenticationManager.completePendingRegistration(pendingToken, result.token)) {
                            return Result.failure(IllegalStateException("Registration session no longer active"))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        return Result.failure(error)
                    }
                    accountWork.run {
                        if (authenticationManager.getAuthTokenOrNull() != result.token) {
                            throw CancellationException("Registration session changed")
                        }
                        upsertLocalProfile(name = name, username = username, bio = bio)
                    }
                    Result.success(Unit)
                }
                is CompleteGoogleRegistrationResult.UsernameAlreadyExists -> {
                    Result.failure(IllegalStateException("USERNAME_ALREADY_EXISTS"))
                }
                is CompleteGoogleRegistrationResult.Failure -> {
                    Result.failure(IllegalStateException("Failed to complete registration"))
                }
            }
        }

        return accountWork.run {
            val response = profileRepository.edit(editProfileData)
            accountWork.ensureCurrent()
            when (response) {
                is UpdateDataResponse.Success -> {
                    upsertLocalProfile(name = name, username = username, bio = bio)
                    Result.success(Unit)
                }
                is UpdateDataResponse.Failure -> Result.failure(IllegalStateException("Failed to update profile"))
            }
        }
    }

    override suspend fun applyProfileMedia(kind: String, mediaUrl: String): Result<AppliedProfileMedia> = accountWork.run {
        val applied = profileRepository.updateProfileMedia(kind, mediaUrl)
            ?: return@run Result.failure(IllegalStateException("Failed to update profile media"))
        accountWork.ensureCurrent()
        val now = currentTimeMillis()
        profileLocalStore.getProfile(SELF_PROFILE_CACHE_KEY)?.let { profile ->
            val updated = if (kind == "avatar") profile.copy(avatarUrl = applied.url, avatarThumb = applied.thumb)
                else profile.copy(backgroundUrl = applied.url, backgroundThumb = applied.thumb, backgroundUpdatedAt = applied.updatedAt)
            accountWork.ensureCurrent()
            profileLocalStore.upsertProfile(SELF_PROFILE_CACHE_KEY, updated, now)
        }
        Result.success(applied)
    }

    private suspend fun upsertLocalProfile(name: String, username: String, bio: String) {
        val updatedAt = currentTimeMillis()
        upsertSelfProfileCache(
            profileLocalStore = profileLocalStore,
            updatedAt = updatedAt,
        ) { cached ->
            PublicProfile(
                id = SELF_USER_ID,
                name = ProfileName.create(name),
                username = ProfileUsername.create(username),
                description = ProfileDescription.create(bio),
                avatarUrl = cached?.avatarUrl,
                avatarThumb = cached?.avatarThumb,
                backgroundThumb = cached?.backgroundThumb,
                backgroundUrl = cached?.backgroundUrl,
                backgroundUpdatedAt = cached?.backgroundUpdatedAt,
                totalLikesReceived = cached?.totalLikesReceived ?: 0,
            )
        }
        usernameToIdCache.put(username.trim(), SELF_PROFILE_CACHE_KEY)
    }

    private companion object {
        const val SELF_USER_ID = "me"
    }
}
