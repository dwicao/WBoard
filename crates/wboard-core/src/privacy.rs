//! Privacy policy evaluation, ported 1:1 from `PrivacyGuard`.
//! Inputs are the raw `EditorInfo` ints/strings; Android constants mirrored.

// android.text.InputType
pub const TYPE_MASK_CLASS: i32 = 0x0000_000F;
pub const TYPE_MASK_VARIATION: i32 = 0x0000_0FF0;
pub const TYPE_MASK_FLAGS: i32 = 0x00FF_F000;
pub const TYPE_CLASS_TEXT: i32 = 0x01;
pub const TYPE_CLASS_NUMBER: i32 = 0x02;
pub const TYPE_CLASS_PHONE: i32 = 0x03;
pub const TYPE_CLASS_DATETIME: i32 = 0x04;

pub const TYPE_TEXT_VARIATION_URI: i32 = 0x10;
pub const TYPE_TEXT_VARIATION_EMAIL_ADDRESS: i32 = 0x20;
pub const TYPE_TEXT_VARIATION_PASSWORD: i32 = 0x80;
pub const TYPE_TEXT_VARIATION_VISIBLE_PASSWORD: i32 = 0x90;
pub const TYPE_TEXT_VARIATION_FILTER: i32 = 0xB0;
pub const TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS: i32 = 0xD0;
pub const TYPE_TEXT_VARIATION_WEB_PASSWORD: i32 = 0xE0;

pub const TYPE_TEXT_FLAG_NO_SUGGESTIONS: i32 = 0x0008_0000;
pub const TYPE_NUMBER_VARIATION_PASSWORD: i32 = 0x10;

// android.view.inputmethod.EditorInfo
pub const IME_MASK_ACTION: i32 = 0x0000_00FF;
pub const IME_ACTION_GO: i32 = 2;
pub const IME_ACTION_SEARCH: i32 = 3;
pub const IME_FLAG_NO_PERSONALIZED_LEARNING: i32 = 0x0100_0000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FieldPolicy {
    pub is_password_or_sensitive: bool,
    pub allow_predictions: bool,
    pub allow_autocorrect: bool,
    pub allow_learning: bool,
    pub allow_voice_input: bool,
    pub prefer_numeric_layout: bool,
}

impl FieldPolicy {
    pub fn permissive() -> FieldPolicy {
        FieldPolicy {
            is_password_or_sensitive: false,
            allow_predictions: true,
            allow_autocorrect: true,
            allow_learning: false,
            allow_voice_input: true,
            prefer_numeric_layout: false,
        }
    }

    pub fn to_jni_array(&self) -> [i32; 6] {
        [
            self.is_password_or_sensitive as i32,
            self.allow_predictions as i32,
            self.allow_autocorrect as i32,
            self.allow_learning as i32,
            self.allow_voice_input as i32,
            self.prefer_numeric_layout as i32,
        ]
    }
}

pub fn is_password_variation(input_class: i32, variation: i32) -> bool {
    if input_class == TYPE_CLASS_NUMBER {
        return variation == TYPE_NUMBER_VARIATION_PASSWORD;
    }
    if input_class == TYPE_CLASS_TEXT {
        return variation == TYPE_TEXT_VARIATION_PASSWORD
            || variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            || variation == TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }
    false
}

/// Evaluates one editor field. `has_editor_info` mirrors the Kotlin
/// `evaluate(null)` permissive default (used before the first field binds).
pub fn evaluate(
    has_editor_info: bool,
    input_type: i32,
    ime_options: i32,
    action_id: i32,
    has_action_label: bool,
    private_ime_options: &str,
) -> FieldPolicy {
    if !has_editor_info {
        return FieldPolicy::permissive();
    }

    let input_class = input_type & TYPE_MASK_CLASS;
    let variation = input_type & TYPE_MASK_VARIATION;
    let flags = input_type & TYPE_MASK_FLAGS;

    let is_password = is_password_variation(input_class, variation);
    let no_personalized_learning =
        ime_options & IME_FLAG_NO_PERSONALIZED_LEARNING != 0;
    let private_options = private_ime_options.to_lowercase();
    let has_incognito_private_option = private_options.contains("incognito")
        || private_options.contains("nopersonalizedlearning");

    let is_numeric = input_class == TYPE_CLASS_NUMBER
        || input_class == TYPE_CLASS_PHONE
        || input_class == TYPE_CLASS_DATETIME;

    let no_suggestions_flag = flags & TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0;
    let is_structured_field = input_class == TYPE_CLASS_TEXT
        && (variation == TYPE_TEXT_VARIATION_URI
            || variation == TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            || variation == TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            || variation == TYPE_TEXT_VARIATION_FILTER);

    let masked_action = ime_options & IME_MASK_ACTION;
    let is_query_field = masked_action == IME_ACTION_SEARCH || masked_action == IME_ACTION_GO;
    let has_custom_action = action_id != 0 && has_action_label;

    let allow_predictions = !is_password && !is_numeric && !no_suggestions_flag;
    let allow_autocorrect = allow_predictions && !is_structured_field && !is_query_field && !has_custom_action;
    let allow_learning = !is_password
        && !is_numeric
        && !no_personalized_learning
        && !has_incognito_private_option;
    let allow_voice = !is_password && !is_numeric;

    FieldPolicy {
        is_password_or_sensitive: is_password,
        allow_predictions,
        allow_autocorrect,
        allow_learning,
        allow_voice_input: allow_voice,
        prefer_numeric_layout: is_numeric,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TYPE_TEXT_FLAG_MULTI_LINE: i32 = 0x0002_0000;
    const IME_ACTION_SEND: i32 = 4;
    const IME_FLAG_NO_ENTER_ACTION: i32 = 0x4000_0000;

    fn eval(input_type: i32, ime_options: i32) -> FieldPolicy {
        evaluate(true, input_type, ime_options, 0, false, "")
    }

    #[test]
    fn mirrored_android_constants_match_documented_values() {
        // Values verified against the Android SDK documentation for
        // android.text.InputType / android.view.inputmethod.EditorInfo.
        assert_eq!(TYPE_MASK_CLASS, 0x0000_000F);
        assert_eq!(TYPE_MASK_VARIATION, 0x0000_0FF0);
        assert_eq!(TYPE_MASK_FLAGS, 0x00FF_F000);
        assert_eq!(TYPE_TEXT_FLAG_NO_SUGGESTIONS, 0x0008_0000);
        assert_eq!(TYPE_TEXT_VARIATION_WEB_PASSWORD, 0xE0);
        assert_eq!(IME_MASK_ACTION, 0xFF);
        assert_eq!(IME_FLAG_NO_PERSONALIZED_LEARNING, 0x0100_0000);
        assert_eq!(IME_FLAG_NO_ENTER_ACTION, 0x4000_0000);
        // Every text flag we test for must live inside TYPE_MASK_FLAGS,
        // otherwise `input_type & TYPE_MASK_FLAGS` would silently drop it.
        assert_ne!(TYPE_TEXT_FLAG_NO_SUGGESTIONS & TYPE_MASK_FLAGS, 0);
        assert_ne!(TYPE_TEXT_FLAG_MULTI_LINE & TYPE_MASK_FLAGS, 0);
        assert_eq!(TYPE_TEXT_FLAG_NO_SUGGESTIONS & !TYPE_MASK_FLAGS, 0);
    }

    #[test]
    fn no_suggestions_flag_disables_predictions() {
        let policy = eval(TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_NO_SUGGESTIONS, 0);
        assert!(!policy.allow_predictions);
        assert!(!policy.allow_autocorrect);
        assert!(policy.allow_learning);
    }

    #[test]
    fn password_field_disables_predictions_learning_and_voice() {
        let policy = eval(TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_PASSWORD, 0);
        assert!(policy.is_password_or_sensitive);
        assert!(!policy.allow_predictions);
        assert!(!policy.allow_autocorrect);
        assert!(!policy.allow_learning);
        assert!(!policy.allow_voice_input);
    }

    #[test]
    fn incognito_flag_disables_learning_but_keeps_standard_predictions() {
        let policy = eval(TYPE_CLASS_TEXT, IME_FLAG_NO_PERSONALIZED_LEARNING);
        assert!(!policy.is_password_or_sensitive);
        assert!(policy.allow_predictions);
        assert!(!policy.allow_learning);
    }

    #[test]
    fn search_field_keeps_predictions_but_disables_autocorrect() {
        let policy = eval(TYPE_CLASS_TEXT, IME_ACTION_SEARCH);
        assert!(policy.allow_predictions);
        assert!(!policy.allow_autocorrect);
    }

    #[test]
    fn go_field_disables_autocorrect() {
        let policy = eval(TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE, IME_ACTION_GO);
        assert!(!policy.allow_autocorrect);
    }

    #[test]
    fn send_chat_field_keeps_autocorrect() {
        let policy = eval(
            TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE,
            IME_ACTION_SEND | IME_FLAG_NO_ENTER_ACTION,
        );
        assert!(policy.allow_predictions);
        assert!(policy.allow_autocorrect);
    }

    #[test]
    fn phone_field_prefers_numeric_layout() {
        let policy = eval(TYPE_CLASS_PHONE, 0);
        assert!(policy.prefer_numeric_layout);
        assert!(!policy.allow_predictions);
    }

    #[test]
    fn null_editor_info_is_permissive_except_learning() {
        let policy = evaluate(false, 0, 0, 0, false, "");
        assert_eq!(policy, FieldPolicy::permissive());
        assert!(policy.allow_predictions);
        assert!(!policy.allow_learning);
    }
}
