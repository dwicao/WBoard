package com.wboard.ime.ui

import android.content.Context
import android.content.res.Configuration
import com.wboard.ime.bridge.WBoardRust
import com.wboard.ime.prefs.WBoardPrefs

/**
 * Theme colors, resolved by the Rust core (`theme.rs`). This data class is
 * the shell-side DTO the custom views paint with; the color tables and the
 * AUTO day/night resolution live in Rust.
 */
data class KeyboardTheme(
    val isDark: Boolean,
    val background: Int,
    val stripBackground: Int,
    val keyBg: Int,
    val keyPressedBg: Int,
    val specialKeyBg: Int,
    val accentBg: Int,
    val accentText: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val chipHighlightBg: Int,
    val divider: Int,
    val popupBg: Int,
    val voiceActiveBg: Int
) {
    companion object {
        val LIGHT: KeyboardTheme = fromRustArray(
            WBoardRust.nativeResolveTheme(1, false)
        )
        val DARK: KeyboardTheme = fromRustArray(
            WBoardRust.nativeResolveTheme(2, false)
        )
        val AMOLED: KeyboardTheme = fromRustArray(
            WBoardRust.nativeResolveTheme(3, false)
        )

        fun resolve(context: Context, mode: WBoardPrefs.ThemeMode): KeyboardTheme {
            val nightMask = context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK
            val isNight = nightMask == Configuration.UI_MODE_NIGHT_YES
            return fromRustArray(
                WBoardRust.nativeResolveTheme(mode.ordinal, isNight)
            )
        }

        private fun fromRustArray(values: IntArray): KeyboardTheme = KeyboardTheme(
            isDark = values[0] != 0,
            background = values[1],
            stripBackground = values[2],
            keyBg = values[3],
            keyPressedBg = values[4],
            specialKeyBg = values[5],
            accentBg = values[6],
            accentText = values[7],
            textPrimary = values[8],
            textSecondary = values[9],
            chipHighlightBg = values[10],
            divider = values[11],
            popupBg = values[12],
            voiceActiveBg = values[13]
        )
    }
}
