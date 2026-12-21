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
}

impl ThemeModeKey {
    pub const fn key(self) -> &'static str {
        match self {
            ThemeModeKey::Auto => "auto",
            ThemeModeKey::Light => "light",
            ThemeModeKey::Dark => "dark",
            ThemeModeKey::Amoled => "amoled",
        }
    }

    pub fn from_key(key: &str) -> ThemeModeKey {
        match key {
            "light" => ThemeModeKey::Light,
            "dark" => ThemeModeKey::Dark,
            "amoled" => ThemeModeKey::Amoled,
            _ => ThemeModeKey::Auto,
        }
    }

    pub fn from_ordinal(value: i32) -> ThemeModeKey {
        match value {
            1 => ThemeModeKey::Light,
            2 => ThemeModeKey::Dark,
            3 => ThemeModeKey::Amoled,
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
}
