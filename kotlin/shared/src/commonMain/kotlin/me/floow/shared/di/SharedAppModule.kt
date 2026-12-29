package me.floow.shared.di

import me.floow.domain.auth.AuthenticationManager
import me.floow.domain.network.NetworkMonitor
import me.floow.domain.utils.Logger
import me.floow.shared.auth.CommonAuthenticationManager
import me.floow.shared.auth.createPlatformGoogleOAuth
import me.floow.shared.network.createNetworkMonitor
import me.floow.shared.media.CommonPostMediaTransferStore
import me.floow.uikit.components.media.transfer.PostMediaTransferStore
import org.koin.dsl.module

class CommonLogger : Logger {
    override fun d(tag: String?, message: String) {
        println("[${tag ?: "Flow"}] $message")
    }
}

val sharedAppModule = module {
    single<Logger> { CommonLogger() }
    single<NetworkMonitor> { createNetworkMonitor() }
    single<PostMediaTransferStore> { CommonPostMediaTransferStore() }
    single { CommonAuthenticationManager(get(), get(), createPlatformGoogleOAuth(), get()) }
    single<AuthenticationManager> { get<CommonAuthenticationManager>() }
}
