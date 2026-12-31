//! Keyboard theming. Colors are ARGB `u32` values (0xAARRGGBB), identical to
//! the Kotlin `android.graphics.Color` ints they replaced. The JNI layer
//! reinterprets them as signed `jint` for Kotlin.
//!
//! `resolve` is also the single source of truth for what the IME window,
//! navigation bar, and the bottom inset area must be painted with: the
//! Kotlin shell applies `background` to the IME window background,
//! navigation bar color, and decor view so no strip of the keyboard
//! (including the gesture-navigation inset at the very bottom) can show the
//! platform-default white in dark mode.

/// Mirrors `WBoardPrefs.ThemeMode` ordinals.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum ThemeMode {
    Auto = 0,
    Light = 1,
    Dark = 2,
    Amoled = 3,
    MaterialYou = 4,
}

impl ThemeMode {
    pub fn from_ordinal(value: i32) -> ThemeMode {
        match value {
            1 => ThemeMode::Light,
            2 => ThemeMode::Dark,
            3 => ThemeMode::Amoled,
            4 => ThemeMode::MaterialYou,
            _ => ThemeMode::Auto,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct KeyboardTheme {
    pub is_dark: bool,
    pub background: u32,
    pub strip_background: u32,
    pub key_bg: u32,
    pub key_pressed_bg: u32,
    pub special_key_bg: u32,
    pub accent_bg: u32,
    pub accent_text: u32,
    pub text_primary: u32,
    pub text_secondary: u32,
    pub chip_highlight_bg: u32,
    pub divider: u32,
    pub popup_bg: u32,
    pub voice_active_bg: u32,
}

impl KeyboardTheme {
    pub const LIGHT: KeyboardTheme = KeyboardTheme {
        is_dark: false,
        background: 0xFFEC_EFF4,
        strip_background: 0xFFE3_E8F0,
        key_bg: 0xFFFF_FFFF,
        key_pressed_bg: 0xFFD8_E0EC,
        special_key_bg: 0xFFD8_DEE9,
        accent_bg: 0xFF0F_766E,
        accent_text: 0xFFFF_FFFF,
        text_primary: 0xFF11_1827,
        text_secondary: 0xFF5B_6472,
        chip_highlight_bg: 0xFFCC_FBF1,
        divider: 0xFFCB_D5E1,
        popup_bg: 0xFFFF_FFFF,
        voice_active_bg: 0xFF0F_766E,
    };

    pub const DARK: KeyboardTheme = KeyboardTheme {
        is_dark: true,
        background: 0xFF14_171D,
        strip_background: 0xFF1B_1F27,
        key_bg: 0xFF26_2B36,
        key_pressed_bg: 0xFF37_3E4D,
        special_key_bg: 0xFF1E_232C,
        accent_bg: 0xFF14_B8A6,
        accent_text: 0xFF04_2F2E,
        text_primary: 0xFFF3_F4F6,
        text_secondary: 0xFF9C_A3AF,
        chip_highlight_bg: 0xFF13_4E4A,
        divider: 0xFF2C_3340,
        popup_bg: 0xFF32_3846,
        voice_active_bg: 0xFF14_B8A6,
    };

    pub const AMOLED: KeyboardTheme = KeyboardTheme {
        is_dark: true,
        background: 0xFF00_0000,
        strip_background: 0xFF0A_0A0A,
        key_bg: 0xFF16_181D,
        key_pressed_bg: 0xFF2A_2E38,
        special_key_bg: 0xFF0F_1115,
        accent_bg: 0xFF2D_D4BF,
        accent_text: 0xFF04_2F2E,
        text_primary: 0xFFF9_FAFB,
        text_secondary: 0xFF9C_A3AF,
        chip_highlight_bg: 0xFF0F_3D39,
        divider: 0xFF1F_242D,
        popup_bg: 0xFF22_2630,
        voice_active_bg: 0xFF2D_D4BF,
    };

    /// `is_system_night` comes from `Configuration.uiMode & UI_MODE_NIGHT_MASK`.
    pub fn resolve(mode: ThemeMode, is_system_night: bool) -> KeyboardTheme {
        match mode {
            ThemeMode::Light => KeyboardTheme::LIGHT,
            ThemeMode::Dark => KeyboardTheme::DARK,
            ThemeMode::Amoled => KeyboardTheme::AMOLED,
            ThemeMode::Auto | ThemeMode::MaterialYou => {
                if is_system_night {
                    KeyboardTheme::DARK
                } else {
                    KeyboardTheme::LIGHT
                }
            }
        }
    }

    /// Flat ARGB array for JNI: `[is_dark, background, strip, key, pressed,
    /// special, accent, accent_text, text_primary, text_secondary, chip,
    /// divider, popup, voice_active]` (flag first, then the 13 colors).
    pub fn to_jni_array(&self) -> [i32; 14] {
        [
            self.is_dark as i32,
            self.background as i32,
            self.strip_background as i32,
            self.key_bg as i32,
            self.key_pressed_bg as i32,
            self.special_key_bg as i32,
            self.accent_bg as i32,
            self.accent_text as i32,
            self.text_primary as i32,
            self.text_secondary as i32,
            self.chip_highlight_bg as i32,
            self.divider as i32,
            self.popup_bg as i32,
            self.voice_active_bg as i32,
        ]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn auto_follows_system_night() {
        assert_eq!(
            KeyboardTheme::resolve(ThemeMode::Auto, true),
            KeyboardTheme::DARK
        );
        assert_eq!(
            KeyboardTheme::resolve(ThemeMode::Auto, false),
            KeyboardTheme::LIGHT
        );
    }

    #[test]
    fn explicit_modes_ignore_system_night() {
        assert_eq!(
            KeyboardTheme::resolve(ThemeMode::Light, true),
            KeyboardTheme::LIGHT
        );
        assert_eq!(
            KeyboardTheme::resolve(ThemeMode::Dark, false),
            KeyboardTheme::DARK
        );
        assert_eq!(
            KeyboardTheme::resolve(ThemeMode::Amoled, false),
            KeyboardTheme::AMOLED
        );
    }

    #[test]
    fn dark_background_is_never_white() {
        // Regression guard for the reported bug: in dark mode the bottom of
        // the keyboard (IME window background / nav inset area) showed white.
        // The shell paints that area with `background`, so every dark theme
        // must resolve to a non-white background and flag itself dark (which
        // also drives light icon appearance on the navigation bar).
        for mode in [ThemeMode::Dark, ThemeMode::Amoled] {
            for night in [true, false] {
                let theme = KeyboardTheme::resolve(mode, night);
                assert!(theme.is_dark, "{mode:?} must be dark");
                assert_ne!(theme.background, 0xFFFF_FFFF);
                assert_ne!(theme.background, KeyboardTheme::LIGHT.background);
            }
        }
        let auto_dark = KeyboardTheme::resolve(ThemeMode::Auto, true);
        assert!(auto_dark.is_dark);
        assert_ne!(auto_dark.background, 0xFFFF_FFFF);
    }
}
