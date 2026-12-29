package me.floow.app.di

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.auth.models.PendingRegistrationInitialData
import me.floow.shared.auth.CommonAuthenticationManager
import me.floow.shared.auth.PendingGoogleRegistration
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val authModule = module {
    single {
        val context = androidContext()
        val preferences = context.getSharedPreferences("flowme.auth", Context.MODE_PRIVATE)
        val tokenKey = "pendingRegistrationToken"
        val nameKey = "pendingRegistrationName"
        val usernameKey = "pendingRegistrationUsername"
        val descriptionKey = "pendingRegistrationDescription"
        val initialRegistration = preferences.getString(tokenKey, null)?.let { token ->
            val name = preferences.getString(nameKey, null)
            val username = preferences.getString(usernameKey, null)
            PendingGoogleRegistration(
                token = token,
                initialData = if (name != null && username != null) {
                    PendingRegistrationInitialData(name, username, preferences.getString(descriptionKey, "").orEmpty())
                } else null,
            )
        }
        CommonAuthenticationManager(
            tokenStorage = get(),
            logger = get(),
            googleOAuth = get(),
            authApi = get(),
            initialRegistration = initialRegistration,
            persistRegistration = { pending ->
                withContext(Dispatchers.IO) {
                    val saved = preferences.edit()
                        .putString(tokenKey, pending?.token)
                        .putString(nameKey, pending?.initialData?.name)
                        .putString(usernameKey, pending?.initialData?.username)
                        .putString(descriptionKey, pending?.initialData?.description)
                        .commit()
                    check(saved) { "Unable to update pending registration" }
                }
            },
            onNewSessionPersisted = {
                // Preserve the Android behavior for an explicitly authenticated new session.
                context.getSharedPreferences("flowme.rescue_sync", Context.MODE_PRIVATE)
                    .edit().putBoolean("is_migration_completed_v2", true).apply()
            },
        )
    }
    single<AuthenticationManager> { get<CommonAuthenticationManager>() }
}
