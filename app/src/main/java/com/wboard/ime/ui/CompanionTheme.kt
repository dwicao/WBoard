package com.wboard.ime.ui

import android.content.Context
import android.content.res.Configuration
import com.wboard.ime.prefs.WBoardPrefs

/**
 * Makes the companion activities follow the in-app keyboard theme
 * preference (Light / Dark / AMOLED), not just the system night mode.
 * The forced uiMode is applied by wrapping the base context with an
 * overridden configuration, so `values-night` resources resolve
 * according to the preference while AUTO keeps following the system.
 */
object CompanionTheme {

    fun wrapBaseContext(base: Context): Context {
        val mode = WBoardPrefs(base).themeMode
        val forcedNight = when (mode) {
            WBoardPrefs.ThemeMode.LIGHT -> false
            WBoardPrefs.ThemeMode.DARK, WBoardPrefs.ThemeMode.AMOLED -> true
            WBoardPrefs.ThemeMode.AUTO, WBoardPrefs.ThemeMode.MATERIAL_YOU -> return base
        }
        val config = Configuration(base.resources.configuration)
        val nightBit = if (forcedNight) {
            Configuration.UI_MODE_NIGHT_YES
        } else {
            Configuration.UI_MODE_NIGHT_NO
        }
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightBit
        return base.createConfigurationContext(config)
    }
}
