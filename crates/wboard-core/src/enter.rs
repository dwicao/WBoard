//! Context-aware Enter key resolution, ported 1:1 from `EnterActionResolver`.
//! Inputs are the raw `EditorInfo.imeOptions` / `InputType` ints; the Android
//! constants behind them are mirrored below.

// android.view.inputmethod.EditorInfo
pub const IME_MASK_ACTION: i32 = 0x0000_00FF;
pub const IME_ACTION_UNSPECIFIED: i32 = 0;
pub const IME_ACTION_NONE: i32 = 1;
pub const IME_ACTION_GO: i32 = 2;
pub const IME_ACTION_SEARCH: i32 = 3;
pub const IME_ACTION_SEND: i32 = 4;
pub const IME_ACTION_NEXT: i32 = 5;
pub const IME_ACTION_DONE: i32 = 6;
pub const IME_ACTION_PREVIOUS: i32 = 7;
pub const IME_FLAG_NO_ENTER_ACTION: i32 = 0x4000_0000;

// android.text.InputType
pub const TYPE_TEXT_FLAG_MULTI_LINE: i32 = 0x0002_0000;

pub const LABEL_SEARCH: &str = "Cari";
pub const LABEL_GO: &str = "Buka";
pub const LABEL_SEND: &str = "Kirim";
pub const LABEL_NEXT: &str = "Lanjut";
pub const LABEL_PREVIOUS: &str = "Kembali";
pub const LABEL_DONE: &str = "Selesai";
pub const LABEL_NEWLINE: &str = "\u{21B5}";
const MAX_LABEL_LENGTH: usize = 16;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum Kind {
    Search = 0,
    Go = 1,
    Send = 2,
    Next = 3,
    Previous = 4,
    Done = 5,
    Custom = 6,
    Newline = 7,
    EnterKeyEvent = 8,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum Mode {
    EditorAction = 0,
    EnterKeyEvent = 1,
    Newline = 2,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Resolved {
    pub kind: Kind,
    pub mode: Mode,
    pub action_id: i32,
    pub label: String,
}

impl Resolved {
    pub fn is_editor_action(&self) -> bool {
        self.mode == Mode::EditorAction
    }
}

fn newline() -> Resolved {
    Resolved {
        kind: Kind::Newline,
        mode: Mode::Newline,
        action_id: 0,
        label: LABEL_NEWLINE.to_string(),
    }
}

fn enter_key_event() -> Resolved {
    Resolved {
        kind: Kind::EnterKeyEvent,
        mode: Mode::EnterKeyEvent,
        action_id: 0,
        label: LABEL_NEWLINE.to_string(),
    }
}

fn editor_action(
    kind: Kind,
    action_id: i32,
    label: &str,
    is_multi_line: bool,
    no_enter_action: bool,
) -> Resolved {
    if !is_multi_line && !no_enter_action {
        Resolved {
            kind,
            mode: Mode::EditorAction,
            action_id,
            label: label.to_string(),
        }
    } else if is_multi_line {
        newline()
    } else {
        enter_key_event()
    }
}

pub fn resolve(
    ime_options: i32,
    input_type: i32,
    custom_action_id: i32,
    custom_action_label: Option<&str>,
) -> Resolved {
    let masked_action = ime_options & IME_MASK_ACTION;
    let no_enter_action = ime_options & IME_FLAG_NO_ENTER_ACTION != 0;
    let is_multi_line = input_type & TYPE_TEXT_FLAG_MULTI_LINE != 0;

    let custom_label = custom_action_label
        .map(str::trim)
        .filter(|s| !s.is_empty());
    if custom_action_id != 0 {
        if let Some(label) = custom_label {
            let truncated: String = label.chars().take(MAX_LABEL_LENGTH).collect();
            return Resolved {
                kind: Kind::Custom,
                mode: Mode::EditorAction,
                action_id: custom_action_id,
                label: truncated,
            };
        }
    }

    match masked_action {
        IME_ACTION_SEARCH => Resolved {
            kind: Kind::Search,
            mode: Mode::EditorAction,
            action_id: masked_action,
            label: LABEL_SEARCH.to_string(),
        },
        IME_ACTION_GO => Resolved {
            kind: Kind::Go,
            mode: Mode::EditorAction,
            action_id: masked_action,
            label: LABEL_GO.to_string(),
        },
        IME_ACTION_SEND => editor_action(
            Kind::Send,
            masked_action,
            LABEL_SEND,
            is_multi_line,
            no_enter_action,
        ),
        IME_ACTION_NEXT => editor_action(
            Kind::Next,
            masked_action,
            LABEL_NEXT,
            is_multi_line,
            no_enter_action,
        ),
        IME_ACTION_PREVIOUS => editor_action(
            Kind::Previous,
            masked_action,
            LABEL_PREVIOUS,
            is_multi_line,
            no_enter_action,
        ),
        IME_ACTION_DONE => editor_action(
            Kind::Done,
            masked_action,
            LABEL_DONE,
            is_multi_line,
            no_enter_action,
        ),
        _ => {
            if is_multi_line {
                newline()
            } else {
                enter_key_event()
            }
        }
    }
}

/// Packed JNI result: kind ordinal, mode ordinal, action id, label —
/// separated by `\u{1F}` (labels cannot contain control characters here
/// because custom labels are trimmed app-provided captions).
pub fn pack(resolved: &Resolved) -> String {
    format!(
        "{}\u{1F}{}\u{1F}{}\u{1F}{}",
        resolved.kind as i32, resolved.mode as i32, resolved.action_id, resolved.label
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    const TYPE_CLASS_TEXT: i32 = 0x01;
    const MULTI_LINE: i32 = TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE;
    const NO_ENTER: i32 = IME_FLAG_NO_ENTER_ACTION;

    fn resolve_with(
        action: i32,
        input_type: i32,
        ime_flags: i32,
        custom_id: i32,
        custom_label: Option<&str>,
    ) -> Resolved {
        resolve(
            action | ime_flags,
            input_type,
            custom_id,
            custom_label,
        )
    }

    fn simple(action: i32) -> Resolved {
        resolve_with(action, TYPE_CLASS_TEXT, 0, 0, None)
    }

    #[test]
    fn search_single_line_performs_editor_action_with_cari_label() {
        let res = simple(IME_ACTION_SEARCH);
        assert_eq!(res.mode, Mode::EditorAction);
        assert_eq!(res.kind, Kind::Search);
        assert_eq!(res.action_id, IME_ACTION_SEARCH);
        assert_eq!(res.label, "Cari");
        assert!(res.is_editor_action());
    }

    #[test]
    fn search_multiline_with_no_enter_flag_still_searches_not_newline() {
        let res = resolve_with(IME_ACTION_SEARCH, MULTI_LINE, NO_ENTER, 0, None);
        assert_eq!(res.mode, Mode::EditorAction);
        assert_eq!(res.label, "Cari");
    }

    #[test]
    fn go_multiline_still_goes() {
        let res = resolve_with(IME_ACTION_GO, MULTI_LINE, NO_ENTER, 0, None);
        assert_eq!(res.mode, Mode::EditorAction);
        assert_eq!(res.label, "Buka");
    }

    #[test]
    fn send_multiline_chat_box_stays_newline_not_send() {
        let res = resolve_with(IME_ACTION_SEND, MULTI_LINE, NO_ENTER, 0, None);
        assert_eq!(res.mode, Mode::Newline);
        assert_eq!(res.label, "\u{21B5}");
    }

    #[test]
    fn send_single_line_performs_send() {
        let res = simple(IME_ACTION_SEND);
        assert_eq!(res.mode, Mode::EditorAction);
        assert_eq!(res.label, "Kirim");
    }

    #[test]
    fn done_and_next_single_line_perform_editor_action() {
        assert_eq!(simple(IME_ACTION_DONE).label, "Selesai");
        assert_eq!(simple(IME_ACTION_DONE).mode, Mode::EditorAction);
        assert_eq!(simple(IME_ACTION_NEXT).label, "Lanjut");
        assert_eq!(simple(IME_ACTION_NEXT).mode, Mode::EditorAction);
    }

    #[test]
    fn previous_single_line_performs_editor_action() {
        let res = simple(IME_ACTION_PREVIOUS);
        assert_eq!(res.mode, Mode::EditorAction);
        assert_eq!(res.action_id, IME_ACTION_PREVIOUS);
        assert_eq!(res.label, "Kembali");
    }

    #[test]
    fn done_multiline_is_newline() {
        let res = resolve_with(IME_ACTION_DONE, MULTI_LINE, NO_ENTER, 0, None);
        assert_eq!(res.mode, Mode::Newline);
        assert_eq!(res.label, "\u{21B5}");
    }

    #[test]
    fn unspecified_single_line_sends_enter_key_event_never_newline() {
        for action in [IME_ACTION_UNSPECIFIED, IME_ACTION_NONE] {
            let res = simple(action);
            assert_eq!(res.mode, Mode::EnterKeyEvent);
            assert_eq!(res.kind, Kind::EnterKeyEvent);
            assert_eq!(res.label, "\u{21B5}");
        }
    }

    #[test]
    fn unspecified_multiline_is_newline() {
        assert_eq!(
            resolve_with(IME_ACTION_UNSPECIFIED, MULTI_LINE, 0, 0, None).mode,
            Mode::Newline
        );
        assert_eq!(
            resolve_with(IME_ACTION_NONE, MULTI_LINE, 0, 0, None).mode,
            Mode::Newline
        );
    }

    #[test]
    fn unknown_action_follows_single_vs_multiline() {
        assert_eq!(simple(99).mode, Mode::EnterKeyEvent);
        assert_eq!(
            resolve_with(99, MULTI_LINE, 0, 0, None).mode,
            Mode::Newline
        );
    }

    #[test]
    fn send_single_line_with_no_enter_flag_degrades_to_key_event() {
        let res = resolve_with(IME_ACTION_SEND, TYPE_CLASS_TEXT, NO_ENTER, 0, None);
        assert_eq!(res.mode, Mode::EnterKeyEvent);
    }

    #[test]
    fn custom_labelled_action_wins_with_app_label_and_id() {
        let res = resolve_with(IME_ACTION_UNSPECIFIED, TYPE_CLASS_TEXT, 0, 42, Some("  Masuk  "));
        assert_eq!(res.mode, Mode::EditorAction);
        assert_eq!(res.kind, Kind::Custom);
        assert_eq!(res.action_id, 42);
        assert_eq!(res.label, "Masuk");
    }

    #[test]
    fn custom_action_without_label_falls_back_to_masked_action() {
        let res = resolve_with(IME_ACTION_SEARCH, TYPE_CLASS_TEXT, 0, 42, Some("   "));
        assert_eq!(res.kind, Kind::Search);
        assert_eq!(res.action_id, IME_ACTION_SEARCH);
    }

    #[test]
    fn no_editor_info_defaults_single_line_key_event() {
        let res = resolve(0, TYPE_CLASS_TEXT, 0, None);
        assert_eq!(res.mode, Mode::EnterKeyEvent);
    }
}
