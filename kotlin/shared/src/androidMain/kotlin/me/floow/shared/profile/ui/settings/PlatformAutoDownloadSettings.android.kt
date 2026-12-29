package me.floow.shared.profile.ui.settings

import me.floow.database.AndroidDatabaseContext
import me.floow.domain.settings.AutoDownloadConfig
import me.floow.domain.settings.AutoDownloadPreset
import me.floow.uikit.settings.MediaAutoDownloadSettings

actual object PlatformAutoDownloadSettings {
    actual fun load(): AutoDownloadConfig = runCatching {
        MediaAutoDownloadSettings.getConfig(AndroidDatabaseContext.get())
    }.getOrDefault(AutoDownloadConfig())

    actual fun save(config: AutoDownloadConfig) {
        val context = AndroidDatabaseContext.get()
        MediaAutoDownloadSettings.setPreset(context, config.preset)
        MediaAutoDownloadSettings.setCellularEnabled(context, config.cellularEnabled)
        MediaAutoDownloadSettings.setWifiEnabled(context, config.wifiEnabled)
        MediaAutoDownloadSettings.setRoamingEnabled(context, config.roamingEnabled)
    }
}
