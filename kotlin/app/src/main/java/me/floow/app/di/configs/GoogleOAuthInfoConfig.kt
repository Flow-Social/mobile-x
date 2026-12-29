package me.floow.app.di.configs

import me.floow.api.config.AppBuildConfig
import me.floow.auth.models.GoogleOAuthInfo

val googleOAuthInfoConfig = GoogleOAuthInfo(
    clientId = AppBuildConfig.GOOGLE_CLIENT_ID,
    redirectUri = AppBuildConfig.GOOGLE_REDIRECT_URI
)