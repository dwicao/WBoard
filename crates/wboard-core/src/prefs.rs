//! Preference enum keys and defaults. Storage itself stays in the Android
//! shell (`SharedPreferences` is an Android API); the mapping rules — which
//! key selects which mode, and the fallback when a stored key is unknown —
//! live here so they are unit-testable without Android.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum ThemeModeKey {
    Auto = 0,
    Light = 1,
    Dark = 2,
    Amoled = 3,
    MaterialYou = 4,
}

impl ThemeModeKey {
    pub const fn key(self) -> &'static str {
        match self {
            ThemeModeKey::Auto => "auto",
            ThemeModeKey::Light => "light",
            ThemeModeKey::Dark => "dark",
            ThemeModeKey::Amoled => "amoled",
            ThemeModeKey::MaterialYou => "material_you",
        }
    }

    pub fn from_key(key: &str) -> ThemeModeKey {
        match key {
            "light" => ThemeModeKey::Light,
            "dark" => ThemeModeKey::Dark,
            "amoled" => ThemeModeKey::Amoled,
            "material_you" => ThemeModeKey::MaterialYou,
            _ => ThemeModeKey::Auto,
        }
    }

    pub fn from_ordinal(value: i32) -> ThemeModeKey {
        match value {
            1 => ThemeModeKey::Light,
            2 => ThemeModeKey::Dark,
            3 => ThemeModeKey::Amoled,
            4 => ThemeModeKey::MaterialYou,
            _ => ThemeModeKey::Auto,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum HeightPresetKey {
    Compact = 0,
    Normal = 1,
    Tall = 2,
}

impl HeightPresetKey {
    pub const fn key(self) -> &'static str {
        match self {
            HeightPresetKey::Compact => "compact",
            HeightPresetKey::Normal => "normal",
            HeightPresetKey::Tall => "tall",
        }
    }

    pub const fn scale(self) -> f32 {
        match self {
            HeightPresetKey::Compact => 0.88,
            HeightPresetKey::Normal => 1.0,
            HeightPresetKey::Tall => 1.14,
        }
    }

    pub fn from_key(key: &str) -> HeightPresetKey {
        match key {
            "compact" => HeightPresetKey::Compact,
            "tall" => HeightPresetKey::Tall,
            _ => HeightPresetKey::Normal,
        }
    }

    pub fn from_ordinal(value: i32) -> HeightPresetKey {
        match value {
            0 => HeightPresetKey::Compact,
            2 => HeightPresetKey::Tall,
            _ => HeightPresetKey::Normal,
        }
    }
}

/// Haptic strength for key presses, on top of the on/off toggle the
/// shell stores separately.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum HapticIntensityKey {
    Light = 0,
    Medium = 1,
    Strong = 2,
}

impl HapticIntensityKey {
    pub const fn key(self) -> &'static str {
        match self {
            HapticIntensityKey::Light => "light",
            HapticIntensityKey::Medium => "medium",
            HapticIntensityKey::Strong => "strong",
        }
    }

    /// Vibration duration in milliseconds the shell applies on API 26+;
    /// older devices fall back to a fixed key-press haptic constant.
    pub const fn duration_ms(self) -> i32 {
        match self {
            HapticIntensityKey::Light => 10,
            HapticIntensityKey::Medium => 22,
            HapticIntensityKey::Strong => 38,
        }
    }

    pub fn from_key(key: &str) -> HapticIntensityKey {
        match key {
            "light" => HapticIntensityKey::Light,
            "strong" => HapticIntensityKey::Strong,
            _ => HapticIntensityKey::Medium,
        }
    }

    pub fn from_ordinal(value: i32) -> HapticIntensityKey {
        match value {
            0 => HapticIntensityKey::Light,
            2 => HapticIntensityKey::Strong,
            _ => HapticIntensityKey::Medium,
        }
    }
}

/// One-handed mode: which side the keyboard hugs (off = full width).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum OneHandedModeKey {
    Off = 0,
    Left = 1,
    Right = 2,
}

impl OneHandedModeKey {
    pub const fn key(self) -> &'static str {
        match self {
            OneHandedModeKey::Off => "off",
            OneHandedModeKey::Left => "left",
            OneHandedModeKey::Right => "right",
        }
    }

    pub fn from_key(key: &str) -> OneHandedModeKey {
        match key {
            "left" => OneHandedModeKey::Left,
            "right" => OneHandedModeKey::Right,
            _ => OneHandedModeKey::Off,
        }
    }

    pub fn from_ordinal(value: i32) -> OneHandedModeKey {
        match value {
            1 => OneHandedModeKey::Left,
            2 => OneHandedModeKey::Right,
            _ => OneHandedModeKey::Off,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn theme_mode_round_trips_and_falls_back_to_auto() {
        for mode in [
            ThemeModeKey::Auto,
            ThemeModeKey::Light,
            ThemeModeKey::Dark,
            ThemeModeKey::Amoled,
            ThemeModeKey::MaterialYou,
        ] {
            assert_eq!(ThemeModeKey::from_key(mode.key()), mode);
            assert_eq!(ThemeModeKey::from_ordinal(mode as i32), mode);
        }
        assert_eq!(ThemeModeKey::from_key(""), ThemeModeKey::Auto);
        assert_eq!(ThemeModeKey::from_key("bogus"), ThemeModeKey::Auto);
        assert_eq!(ThemeModeKey::from_ordinal(99), ThemeModeKey::Auto);
        assert_eq!(ThemeModeKey::from_ordinal(-1), ThemeModeKey::Auto);
    }

    #[test]
    fn height_preset_round_trips_scales_and_falls_back_to_normal() {
        assert_eq!(HeightPresetKey::from_key("compact").scale(), 0.88);
        assert_eq!(HeightPresetKey::from_key("normal").scale(), 1.0);
        assert_eq!(HeightPresetKey::from_key("tall").scale(), 1.14);
        assert_eq!(HeightPresetKey::from_key(""), HeightPresetKey::Normal);
        assert_eq!(HeightPresetKey::from_key("huge"), HeightPresetKey::Normal);
        assert_eq!(HeightPresetKey::from_ordinal(0), HeightPresetKey::Compact);
        assert_eq!(HeightPresetKey::from_ordinal(2), HeightPresetKey::Tall);
        assert_eq!(HeightPresetKey::from_ordinal(7), HeightPresetKey::Normal);
    }

    #[test]
    fn haptic_intensity_round_trips_and_falls_back_to_medium() {
        for mode in [
            HapticIntensityKey::Light,
            HapticIntensityKey::Medium,
            HapticIntensityKey::Strong,
        ] {
            assert_eq!(HapticIntensityKey::from_key(mode.key()), mode);
            assert_eq!(HapticIntensityKey::from_ordinal(mode as i32), mode);
        }
        assert_eq!(HapticIntensityKey::from_key(""), HapticIntensityKey::Medium);
        assert_eq!(
            HapticIntensityKey::from_key("bogus"),
            HapticIntensityKey::Medium
        );
        assert_eq!(
            HapticIntensityKey::from_ordinal(99),
            HapticIntensityKey::Medium
        );
        let light = HapticIntensityKey::Light.duration_ms();
        let medium = HapticIntensityKey::Medium.duration_ms();
        let strong = HapticIntensityKey::Strong.duration_ms();
        assert!(light < medium && medium < strong);
    }

    #[test]
    fn one_handed_mode_round_trips_and_falls_back_to_off() {
        for mode in [
            OneHandedModeKey::Off,
            OneHandedModeKey::Left,
            OneHandedModeKey::Right,
        ] {
            assert_eq!(OneHandedModeKey::from_key(mode.key()), mode);
            assert_eq!(OneHandedModeKey::from_ordinal(mode as i32), mode);
        }
        assert_eq!(OneHandedModeKey::from_key(""), OneHandedModeKey::Off);
        assert_eq!(OneHandedModeKey::from_key("bogus"), OneHandedModeKey::Off);
        assert_eq!(OneHandedModeKey::from_ordinal(99), OneHandedModeKey::Off);
    }
}
