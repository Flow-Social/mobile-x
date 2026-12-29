package me.floow.shared.profile.ui.settings

import platform.Foundation.NSUserDefaults

actual object PlatformThemeBridge {
    private const val KEY_THEME_MODE = "flow_theme_mode"

    actual fun getTheme(): AppThemeMode {
        val value = NSUserDefaults.standardUserDefaults.stringForKey(KEY_THEME_MODE)
        return when (value) {
            "LIGHT" -> AppThemeMode.LIGHT
            "DARK" -> AppThemeMode.DARK
            else -> AppThemeMode.SYSTEM
        }
    }

    actual fun setTheme(mode: AppThemeMode) {
        NSUserDefaults.standardUserDefaults.setObject(mode.name, forKey = KEY_THEME_MODE)
    }

    private const val KEY_ICON_MODE = "flow_app_icon"

    actual fun getIcon(): AppIconMode = when (NSUserDefaults.standardUserDefaults.stringForKey(KEY_ICON_MODE)) {
        "DARK" -> AppIconMode.DARK
        "HALLOWEEN" -> AppIconMode.HALLOWEEN
        "CHRISTMAS" -> AppIconMode.CHRISTMAS
        else -> AppIconMode.DEFAULT
    }

    actual fun setIcon(mode: AppIconMode) {
        NSUserDefaults.standardUserDefaults.setObject(mode.name, forKey = KEY_ICON_MODE)
    }
}
