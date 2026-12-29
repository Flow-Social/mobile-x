package me.floow.shared.profile.ui.settings

import android.content.Context
import org.koin.core.context.GlobalContext

actual object PlatformThemeBridge {
    private const val PREFS_NAME = "flow_theme_prefs"
    private const val KEY_THEME_MODE = "theme_mode"

    actual fun getTheme(): AppThemeMode {
        val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return AppThemeMode.SYSTEM
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return when (prefs.getString(KEY_THEME_MODE, null)) {
            "LIGHT" -> AppThemeMode.LIGHT
            "DARK" -> AppThemeMode.DARK
            else -> AppThemeMode.SYSTEM
        }
    }

    actual fun setTheme(mode: AppThemeMode) {
        val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    private const val ICON_PREFS_NAME = "flow_app_icon"
    private const val ICON_KEY = "mode"

    actual fun getIcon(): AppIconMode {
        val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return AppIconMode.DEFAULT
        return runCatching { AppIconMode.valueOf(context.getSharedPreferences(ICON_PREFS_NAME, Context.MODE_PRIVATE).getString(ICON_KEY, null) ?: "DEFAULT") }
            .getOrDefault(AppIconMode.DEFAULT)
    }

    actual fun setIcon(mode: AppIconMode) {
        val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return
        val packageManager = context.packageManager
        val packageName = context.packageName
        listOf(
            AppIconMode.DEFAULT to ".MainActivityDefault",
            AppIconMode.DARK to ".MainActivityDark",
            AppIconMode.HALLOWEEN to ".MainActivityHalloween",
            AppIconMode.CHRISTMAS to ".MainActivityChristmas",
        ).forEach { (candidate, alias) ->
            packageManager.setComponentEnabledSetting(
                android.content.ComponentName(packageName, "$packageName$alias"),
                if (candidate == mode) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
        }
        context.getSharedPreferences(ICON_PREFS_NAME, Context.MODE_PRIVATE).edit().putString(ICON_KEY, mode.name).apply()
    }
}
