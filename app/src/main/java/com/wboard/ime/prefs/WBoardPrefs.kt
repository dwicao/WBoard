package com.wboard.ime.prefs

import android.content.Context
import android.content.SharedPreferences
import com.wboard.ime.bridge.WBoardRust

/**
 * Privacy-first local preferences stored strictly in private app SharedPreferences.
 * Cloud backup and device transfer are disabled in AndroidManifest / data_extraction_rules.
 */
class WBoardPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Key mapping, fallbacks, and height scales are resolved by the Rust
    // core (`prefs.rs`); these enums are the shell-side representations.
    enum class ThemeMode(val key: String, val label: String) {
        AUTO("auto", "System Default"),
        LIGHT("light", "Light Minimal"),
        DARK("dark", "Dark Slate"),
        AMOLED("amoled", "AMOLED Black"),
        MATERIAL_YOU("material_you", "Material You");

        companion object {
            fun fromKey(key: String?): ThemeMode {
                if (!WBoardRust.available) {
                    return when (key) {
                        "light" -> LIGHT
                        "dark" -> DARK
                        "amoled" -> AMOLED
                        "material_you" -> MATERIAL_YOU
                        else -> AUTO
                    }
                }
                return runCatching {
                    entries.getOrElse(WBoardRust.nativeThemeModeFromKey(key ?: "")) { AUTO }
                }.getOrDefault(AUTO)
            }
        }
    }

    enum class HeightPreset(val key: String, val label: String) {
        COMPACT("compact", "Compact"),
        NORMAL("normal", "Normal"),
        TALL("tall", "Tall");

        val scale: Float
            get() {
                val fallback = when (ordinal) {
                    0 -> 0.88f
                    2 -> 1.14f
                    else -> 1.0f
                }
                if (!WBoardRust.available) return fallback
                return runCatching { WBoardRust.nativeHeightScale(ordinal) }.getOrDefault(fallback)
            }

        companion object {
            fun fromKey(key: String?): HeightPreset {
                if (!WBoardRust.available) {
                    return when (key) {
                        "compact" -> COMPACT
                        "tall" -> TALL
                        else -> NORMAL
                    }
                }
                return runCatching {
                    entries.getOrElse(WBoardRust.nativeHeightFromKey(key ?: "")) { NORMAL }
                }.getOrDefault(NORMAL)
            }
        }
    }

    enum class HapticIntensity(val key: String, val label: String) {
        LIGHT("light", "Light"),
        MEDIUM("medium", "Medium"),
        STRONG("strong", "Strong");

        val durationMs: Int
            get() {
                val fallback = when (this) {
                    LIGHT -> 10
                    MEDIUM -> 22
                    STRONG -> 38
                }
                if (!WBoardRust.available) return fallback
                return runCatching { WBoardRust.nativeHapticDurationMs(ordinal) }
                    .getOrDefault(fallback)
            }

        companion object {
            fun fromKey(key: String?): HapticIntensity {
                if (!WBoardRust.available) {
                    return when (key) {
                        "light" -> LIGHT
                        "strong" -> STRONG
                        else -> MEDIUM
                    }
                }
                return runCatching {
                    entries.getOrElse(WBoardRust.nativeHapticFromKey(key ?: "")) { MEDIUM }
                }.getOrDefault(MEDIUM)
            }
        }
    }

    enum class OneHandedMode(val key: String, val label: String) {
        OFF("off", "Off"),
        LEFT("left", "Left"),
        RIGHT("right", "Right");

        companion object {
            fun fromKey(key: String?): OneHandedMode {
                if (!WBoardRust.available) {
                    return when (key) {
                        "left" -> LEFT
                        "right" -> RIGHT
                        else -> OFF
                    }
                }
                return runCatching {
                    entries.getOrElse(WBoardRust.nativeOneHandedFromKey(key ?: "")) { OFF }
                }.getOrDefault(OFF)
            }
        }
    }

    var themeMode: ThemeMode
        get() = ThemeMode.fromKey(prefs.getString(KEY_THEME_MODE, ThemeMode.AUTO.key))
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value.key).apply()

    var heightPreset: HeightPreset
        get() = HeightPreset.fromKey(prefs.getString(KEY_HEIGHT_PRESET, HeightPreset.NORMAL.key))
        set(value) = prefs.edit().putString(KEY_HEIGHT_PRESET, value.key).apply()

    var showNumberRow: Boolean
        get() = prefs.getBoolean(KEY_NUMBER_ROW, false)
        set(value) = prefs.edit().putBoolean(KEY_NUMBER_ROW, value).apply()

    var keyPopupEnabled: Boolean
        get() = prefs.getBoolean(KEY_POPUP, true)
        set(value) = prefs.edit().putBoolean(KEY_POPUP, value).apply()

    var hapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTICS, value).apply()

    var hapticIntensity: HapticIntensity
        get() = HapticIntensity.fromKey(prefs.getString(KEY_HAPTIC_INTENSITY, HapticIntensity.MEDIUM.key))
        set(value) = prefs.edit().putString(KEY_HAPTIC_INTENSITY, value.key).apply()

    var keySoundEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND, false)
        set(value) = prefs.edit().putBoolean(KEY_SOUND, value).apply()

    var oneHandedMode: OneHandedMode
        get() = OneHandedMode.fromKey(prefs.getString(KEY_ONE_HANDED, OneHandedMode.OFF.key))
        set(value) = prefs.edit().putString(KEY_ONE_HANDED, value.key).apply()

    /**
     * Monotonic signal (wall-clock millis) that the learned-words file
     * was wiped from Settings. The IME service watches this key through
     * its preference listener and rebuilds its in-memory engine, so a
     * wipe takes effect immediately instead of lingering in-session.
     */
    var learnedClearedAt: Long
        get() = prefs.getLong(KEY_LEARNED_CLEARED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LEARNED_CLEARED_AT, value).apply()

    fun requestLearnedWordsClear() {
        learnedClearedAt = System.currentTimeMillis()
    }

    /** Per-app keyboard height scales, stored as `pkg=scale;pkg=scale`. */
    fun heightScaleForPackage(pkg: String): Float? {
        val raw = prefs.getString(KEY_APP_HEIGHTS, "") ?: return null
        for (part in raw.split(';')) {
            val eq = part.lastIndexOf('=')
            if (eq > 0 && part.substring(0, eq) == pkg) {
                return part.substring(eq + 1).toFloatOrNull()
            }
        }
        return null
    }

    fun setHeightScaleForPackage(pkg: String, scale: Float) {
        val entries = LinkedHashMap<String, Float>()
        val raw = prefs.getString(KEY_APP_HEIGHTS, "").orEmpty()
        for (part in raw.split(';')) {
            val eq = part.lastIndexOf('=')
            if (eq <= 0) continue
            val value = part.substring(eq + 1).toFloatOrNull() ?: continue
            entries[part.substring(0, eq)] = value
        }
        entries[pkg] = scale
        val encoded = entries.entries.joinToString(";") { "${it.key}=${it.value}" }
        prefs.edit().putString(KEY_APP_HEIGHTS, encoded).apply()
    }

    fun clearAppHeightScales() {
        prefs.edit().remove(KEY_APP_HEIGHTS).apply()
    }

    var predictionsEnabled: Boolean
        get() = prefs.getBoolean(KEY_PREDICTIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_PREDICTIONS, value).apply()

    var autocorrectEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTOCORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOCORRECT, value).apply()

    var shorthandExpansionEnabled: Boolean
        get() = prefs.getBoolean(KEY_SHORTHAND, true)
        set(value) = prefs.edit().putBoolean(KEY_SHORTHAND, value).apply()

    var autoCapitalizeEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAPS, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAPS, value).apply()

    var doubleSpacePeriodEnabled: Boolean
        get() = prefs.getBoolean(KEY_DOUBLE_SPACE_PERIOD, true)
        set(value) = prefs.edit().putBoolean(KEY_DOUBLE_SPACE_PERIOD, value).apply()

    /**
     * Disabled by default for maximum privacy. When enabled, words are still only
     * learned outside sensitive/incognito/password fields and kept in app-private storage.
     */
    var learnWordsLocally: Boolean
        get() = prefs.getBoolean(KEY_LEARN_WORDS, false)
        set(value) = prefs.edit().putBoolean(KEY_LEARN_WORDS, value).apply()

    var voiceInputEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_ENABLED, value).apply()

    var voicePunctuationEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_PUNCTUATION, true)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_PUNCTUATION, value).apply()

    var clipboardEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_CLIPBOARD_ENABLED, value).apply()

    // Default OFF: on API < 33 sensitive clips cannot be detected, so
    // session history only records when the user explicitly opts in.
    var clipboardHistoryEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_HISTORY, false)
        set(value) = prefs.edit().putBoolean(KEY_CLIPBOARD_HISTORY, value).apply()

    var whisperModelId: String
        get() = prefs.getString(KEY_WHISPER_MODEL, "tiny_q5_1") ?: "tiny_q5_1"
        set(value) = prefs.edit().putString(KEY_WHISPER_MODEL, value).apply()

    /** MRU list of recently used emojis (max 16, stored locally). */
    fun getRecentEmojis(): List<String> {
        val raw = prefs.getString(KEY_RECENT_EMOJIS, "") ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        return raw.split('\u001F').filter { it.isNotEmpty() }
    }

    fun recordRecentEmoji(emoji: String) {
        if (emoji.isBlank()) return
        val list = getRecentEmojis().toMutableList()
        list.remove(emoji)
        list.add(0, emoji)
        val trimmed = list.take(16)
        prefs.edit().putString(KEY_RECENT_EMOJIS, trimmed.joinToString("\u001F")).apply()
    }

    /** Bump signal so Settings changes to shortcuts reload immediately in IME. */
    var shortcutsUpdatedAt: Long
        get() = prefs.getLong(KEY_SHORTCUTS_UPDATED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_SHORTCUTS_UPDATED_AT, value).apply()

    fun notifyShortcutsUpdated() {
        shortcutsUpdatedAt = System.currentTimeMillis()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "wboard_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_HEIGHT_PRESET = "height_preset"
        private const val KEY_NUMBER_ROW = "show_number_row"
        private const val KEY_POPUP = "key_popup"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_PREDICTIONS = "predictions"
        private const val KEY_AUTOCORRECT = "autocorrect"
        private const val KEY_SHORTHAND = "shorthand"
        private const val KEY_AUTO_CAPS = "auto_caps"
        private const val KEY_DOUBLE_SPACE_PERIOD = "double_space_period"
        private const val KEY_LEARN_WORDS = "learn_words"
        private const val KEY_VOICE_ENABLED = "voice_enabled"
        private const val KEY_VOICE_PUNCTUATION = "voice_punctuation"
        private const val KEY_CLIPBOARD_ENABLED = "clipboard_enabled"
        private const val KEY_CLIPBOARD_HISTORY = "clipboard_history"
        private const val KEY_WHISPER_MODEL = "whisper_model_id"
        private const val KEY_SOUND = "key_sound"
        private const val KEY_HAPTIC_INTENSITY = "haptic_intensity"
        private const val KEY_ONE_HANDED = "one_handed"
        private const val KEY_APP_HEIGHTS = "app_heights"
        private const val KEY_RECENT_EMOJIS = "recent_emojis"
        private const val KEY_SHORTCUTS_UPDATED_AT = "shortcuts_updated_at"
        const val KEY_LEARNED_CLEARED_AT = "learned_cleared_at"
    }
}
