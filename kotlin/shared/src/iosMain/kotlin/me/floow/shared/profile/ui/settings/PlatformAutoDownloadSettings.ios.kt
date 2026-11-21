package me.floow.shared.profile.ui.settings

import me.floow.domain.settings.AutoDownloadConfig
import me.floow.domain.settings.AutoDownloadPreset
import platform.Foundation.NSUserDefaults

actual object PlatformAutoDownloadSettings {
    private val defaults get() = NSUserDefaults.standardUserDefaults
    actual fun load(): AutoDownloadConfig {
        val preset = defaults.stringForKey("flow_media_preset")?.let {
            runCatching { AutoDownloadPreset.valueOf(it) }.getOrNull()
        } ?: return AutoDownloadConfig()
        val limits = when (preset) {
            AutoDownloadPreset.LOW -> Triple(2L, 5L, 2L)
            AutoDownloadPreset.MEDIUM -> Triple(10L, 15L, 5L)
            AutoDownloadPreset.HIGH -> Triple(50L, 100L, 20L)
            AutoDownloadPreset.DISABLED -> Triple(0L, 0L, 0L)
        }
        val mb = 1024L * 1024L
        return AutoDownloadConfig(
            cellularEnabled = defaults.boolForKey("flow_media_cellular"),
            wifiEnabled = defaults.boolForKey("flow_media_wifi"),
            roamingEnabled = defaults.boolForKey("flow_media_roaming"),
            preset = preset,
            maxPhotoBytes = limits.first * mb,
            maxVideoBytes = limits.second * mb,
            maxVoiceBytes = limits.third * mb,
        )
    }
    actual fun save(config: AutoDownloadConfig) {
        defaults.setObject(config.preset.name, forKey = "flow_media_preset")
        defaults.setBool(config.cellularEnabled, forKey = "flow_media_cellular")
        defaults.setBool(config.wifiEnabled, forKey = "flow_media_wifi")
        defaults.setBool(config.roamingEnabled, forKey = "flow_media_roaming")
    }
}
