package com.wboard.ime.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.core.content.ContextCompat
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
        // Built-in copies of the Rust color tables, used only when
        // libwboard_core.so failed to load (or returned a malformed
        // array) so the keyboard still paints sensibly instead of
        // crashing the IME on startup.
        private val LIGHT_ARRAY = intArrayOf(
            0,
            0xFFEC_EFF4.toInt(), 0xFFE3_E8F0.toInt(), 0xFFFF_FFFF.toInt(),
            0xFFD8_E0EC.toInt(), 0xFFD8_DEE9.toInt(), 0xFF0F_766E.toInt(),
            0xFFFF_FFFF.toInt(), 0xFF11_1827.toInt(), 0xFF5B_6472.toInt(),
            0xFFCC_FBF1.toInt(), 0xFFCB_D5E1.toInt(), 0xFFFF_FFFF.toInt(),
            0xFF0F_766E.toInt()
        )
        private val DARK_ARRAY = intArrayOf(
            1,
            0xFF14_171D.toInt(), 0xFF1B_1F27.toInt(), 0xFF26_2B36.toInt(),
            0xFF37_3E4D.toInt(), 0xFF1E_232C.toInt(), 0xFF14_B8A6.toInt(),
            0xFF04_2F2E.toInt(), 0xFFF3_F4F6.toInt(), 0xFF9C_A3AF.toInt(),
            0xFF13_4E4A.toInt(), 0xFF2C_3340.toInt(), 0xFF32_3846.toInt(),
            0xFF14_B8A6.toInt()
        )
        private val AMOLED_ARRAY = intArrayOf(
            1,
            0xFF00_0000.toInt(), 0xFF0A_0A0A.toInt(), 0xFF16_181D.toInt(),
            0xFF2A_2E38.toInt(), 0xFF0F_1115.toInt(), 0xFF2D_D4BF.toInt(),
            0xFF04_2F2E.toInt(), 0xFFF9_FAFB.toInt(), 0xFF9C_A3AF.toInt(),
            0xFF0F_3D39.toInt(), 0xFF1F_242D.toInt(), 0xFF22_2630.toInt(),
            0xFF2D_D4BF.toInt()
        )

        val LIGHT: KeyboardTheme = fromRustArray(resolveArray(1, false), LIGHT_ARRAY)
        val DARK: KeyboardTheme = fromRustArray(resolveArray(2, false), DARK_ARRAY)
        val AMOLED: KeyboardTheme = fromRustArray(resolveArray(3, false), AMOLED_ARRAY)

        fun resolve(context: Context, mode: WBoardPrefs.ThemeMode): KeyboardTheme {
            val nightMask = context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK
            val isNight = nightMask == Configuration.UI_MODE_NIGHT_YES
            if (mode == WBoardPrefs.ThemeMode.MATERIAL_YOU &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            ) {
                resolveMaterialYou(context, isNight)?.let { return it }
            }
            if (!WBoardRust.available) {
                return when (mode) {
                    WBoardPrefs.ThemeMode.LIGHT -> LIGHT
                    WBoardPrefs.ThemeMode.DARK -> DARK
                    WBoardPrefs.ThemeMode.AMOLED -> AMOLED
                    WBoardPrefs.ThemeMode.AUTO, WBoardPrefs.ThemeMode.MATERIAL_YOU ->
                        if (isNight) DARK else LIGHT
                }
            }
            val fallback = when (mode) {
                WBoardPrefs.ThemeMode.LIGHT -> LIGHT_ARRAY
                WBoardPrefs.ThemeMode.DARK -> DARK_ARRAY
                WBoardPrefs.ThemeMode.AMOLED -> AMOLED_ARRAY
                WBoardPrefs.ThemeMode.AUTO, WBoardPrefs.ThemeMode.MATERIAL_YOU ->
                    if (isNight) DARK_ARRAY else LIGHT_ARRAY
            }
            return fromRustArray(resolveArray(mode.ordinal, isNight), fallback)
        }

        private fun resolveMaterialYou(context: Context, isNight: Boolean): KeyboardTheme? =
            runCatching {
                fun sys(resId: Int): Int = ContextCompat.getColor(context, resId)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
                if (isNight) {
                    KeyboardTheme(
                        isDark = true,
                        background = sys(android.R.color.system_neutral1_900),
                        stripBackground = sys(android.R.color.system_neutral1_900),
                        keyBg = sys(android.R.color.system_neutral1_800),
                        keyPressedBg = sys(android.R.color.system_neutral2_700),
                        specialKeyBg = sys(android.R.color.system_neutral2_800),
                        accentBg = sys(android.R.color.system_accent1_200),
                        accentText = sys(android.R.color.system_accent1_900),
                        textPrimary = sys(android.R.color.system_neutral1_50),
                        textSecondary = sys(android.R.color.system_neutral2_300),
                        chipHighlightBg = sys(android.R.color.system_accent1_800),
                        divider = sys(android.R.color.system_neutral2_700),
                        popupBg = sys(android.R.color.system_neutral2_700),
                        voiceActiveBg = sys(android.R.color.system_accent1_200)
                    )
                } else {
                    KeyboardTheme(
                        isDark = false,
                        background = sys(android.R.color.system_neutral1_100),
                        stripBackground = sys(android.R.color.system_neutral1_100),
                        keyBg = sys(android.R.color.system_neutral1_0),
                        keyPressedBg = sys(android.R.color.system_neutral2_200),
                        specialKeyBg = sys(android.R.color.system_neutral2_100),
                        accentBg = sys(android.R.color.system_accent1_600),
                        accentText = sys(android.R.color.system_neutral1_0),
                        textPrimary = sys(android.R.color.system_neutral1_900),
                        textSecondary = sys(android.R.color.system_neutral2_600),
                        chipHighlightBg = sys(android.R.color.system_accent1_100),
                        divider = sys(android.R.color.system_neutral2_200),
                        popupBg = sys(android.R.color.system_neutral1_0),
                        voiceActiveBg = sys(android.R.color.system_accent1_600)
                    )
                }
            }.getOrNull()

        private fun resolveArray(modeOrdinal: Int, isNight: Boolean): IntArray? {
            if (!WBoardRust.available) return null
            return runCatching {
                WBoardRust.nativeResolveTheme(modeOrdinal, isNight)
            }.getOrNull()
        }

        private fun fromRustArray(values: IntArray?, fallback: IntArray): KeyboardTheme {
            val v = if (values != null && values.size >= 14) values else fallback
            return KeyboardTheme(
                isDark = v[0] != 0,
                background = v[1],
                stripBackground = v[2],
                keyBg = v[3],
                keyPressedBg = v[4],
                specialKeyBg = v[5],
                accentBg = v[6],
                accentText = v[7],
                textPrimary = v[8],
                textSecondary = v[9],
                chipHighlightBg = v[10],
                divider = v[11],
                popupBg = v[12],
                voiceActiveBg = v[13]
            )
        }
    }
}
