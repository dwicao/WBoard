//! Keyboard layout definitions: every key of every mode, ported 1:1 from the
//! Kotlin `KeyboardLayouts` tables.

pub mod key_code {
    pub const SHIFT: i32 = -1;
    pub const BACKSPACE: i32 = -2;
    pub const SPACE: i32 = -3;
    pub const ENTER: i32 = -4;
    pub const MODE_SYMBOLS: i32 = -5;
    pub const MODE_ALPHA: i32 = -6;
    pub const MODE_MORE_SYMBOLS: i32 = -7;
    pub const MODE_EMOJI: i32 = -8;
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum KeyboardMode {
    Alpha = 0,
    Symbols = 1,
    MoreSymbols = 2,
    Numeric = 3,
    Emoji = 4,
}

impl KeyboardMode {
    pub fn from_ordinal(value: i32) -> KeyboardMode {
        match value {
            1 => KeyboardMode::Symbols,
            2 => KeyboardMode::MoreSymbols,
            3 => KeyboardMode::Numeric,
            4 => KeyboardMode::Emoji,
            _ => KeyboardMode::Alpha,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum HoldAction {
    None = 0,
    Clipboard = 1,
    Voice = 2,
    Settings = 3,
}

#[derive(Debug, Clone, PartialEq)]
pub struct KeySpec {
    pub code: i32,
    pub label: String,
    pub weight: f32,
    pub is_special: bool,
    pub is_accent: bool,
    pub hint: Option<String>,
    pub long_press_options: Vec<String>,
    pub hold_action: HoldAction,
}

impl KeySpec {
    fn new(code: i32, label: &str) -> KeySpec {
        KeySpec {
            code,
            label: label.to_string(),
            weight: 1.0,
            is_special: false,
            is_accent: false,
            hint: None,
            long_press_options: Vec::new(),
            hold_action: HoldAction::None,
        }
    }

    fn special(code: i32, label: &str, weight: f32) -> KeySpec {
        KeySpec {
            is_special: true,
            weight,
            ..KeySpec::new(code, label)
        }
    }

    fn accent_enter() -> KeySpec {
        KeySpec {
            is_accent: true,
            weight: 1.5,
            ..KeySpec::new(key_code::ENTER, "\u{21B5}")
        }
    }

    fn space(label: &str) -> KeySpec {
        KeySpec {
            weight: 4.6,
            hold_action: HoldAction::Voice,
            ..KeySpec::new(key_code::SPACE, label)
        }
    }

    fn comma_key() -> KeySpec {
        KeySpec {
            hold_action: HoldAction::Settings,
            ..KeySpec::new(',' as i32, ",")
        }
    }
}

fn key(ch: char) -> KeySpec {
    KeySpec::new(ch as i32, &ch.to_string())
}

fn key_hint(ch: char, hint: &str, long_press: &[&str]) -> KeySpec {
    KeySpec {
        hint: Some(hint.to_string()),
        long_press_options: long_press.iter().map(|s| s.to_string()).collect(),
        ..key(ch)
    }
}

fn emoji_key(emoji: &str) -> KeySpec {
    let code = emoji.chars().next().map(|c| c as i32).unwrap_or(0);
    KeySpec::new(code, emoji)
}

fn number_row() -> Vec<KeySpec> {
    ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0']
        .iter()
        .map(|c| key(*c))
        .collect()
}

fn alpha_top_numbers() -> Vec<KeySpec> {
    vec![
        key_hint('q', "1", &["1"]),
        key_hint('w', "2", &["2"]),
        key_hint('e', "3", &["3", "\u{00E9}", "\u{00E8}"]),
        key_hint('r', "4", &["4"]),
        key_hint('t', "5", &["5"]),
        key_hint('y', "6", &["6"]),
        key_hint('u', "7", &["7", "\u{00FC}"]),
        key_hint('i', "8", &["8"]),
        key_hint('o', "9", &["9"]),
        key_hint('p', "0", &["0"]),
    ]
}

fn alpha_top_symbols() -> Vec<KeySpec> {
    vec![
        key_hint('q', "%", &["%"]),
        key_hint('w', "^", &["^"]),
        key_hint('e', "~", &["~", "\u{00E9}", "\u{00E8}"]),
        key_hint('r', "=", &["="]),
        key_hint('t', "[", &["["]),
        key_hint('y', "]", &["]"]),
        key_hint('u', "<", &["<", "\u{00FC}"]),
        key_hint('i', ">", &[">"]),
        key_hint('o', "{", &["{"]),
        key_hint('p', "}", &["}"]),
    ]
}

fn alpha_lower_rows() -> Vec<Vec<KeySpec>> {
    vec![
        vec![
            key_hint('a', "@", &["@", "\u{00E1}"]),
            key_hint('s', "#", &["#"]),
            key_hint('d', "$", &["$"]),
            key_hint('f', "&", &["&"]),
            key_hint('g', "*", &["*"]),
            key_hint('h', "-", &["-", "_"]),
            key_hint('j', "+", &["+"]),
            key_hint('k', "(", &["("]),
            key_hint('l', ")", &[")"]),
        ],
        vec![
            KeySpec::special(key_code::SHIFT, "\u{21E7}", 1.45),
            key_hint('z', "!", &["!"]),
            key_hint('x', "\"", &["\""]),
            key_hint('c', "'", &["'"]),
            key_hint('v', ":", &[":"]),
            key_hint('b', ";", &[";"]),
            key_hint('n', "/", &["/"]),
            key_hint('m', "?", &["?"]),
            KeySpec::special(key_code::BACKSPACE, "\u{232B}", 1.45),
        ],
        vec![
            KeySpec {
                hold_action: HoldAction::Clipboard,
                ..KeySpec::special(key_code::MODE_SYMBOLS, "?123", 1.4)
            },
            KeySpec::comma_key(),
            KeySpec::space("Bahasa Indonesia"),
            KeySpec {
                hint: Some("\u{2026}".to_string()),
                long_press_options: [",", "?", "!", ":", ";", "-"]
                    .iter()
                    .map(|s| s.to_string())
                    .collect(),
                ..key('.')
            },
            KeySpec::accent_enter(),
        ],
    ]
}

fn symbol_bottom_row(mode_key_code: i32, mode_label: &str) -> Vec<KeySpec> {
    vec![
        KeySpec {
            hold_action: HoldAction::Clipboard,
            ..KeySpec::special(mode_key_code, mode_label, 1.4)
        },
        KeySpec::comma_key(),
        KeySpec::space("Spasi"),
        key('.'),
        KeySpec::accent_enter(),
    ]
}

fn symbol_rows(with_number_row: bool) -> Vec<Vec<KeySpec>> {
    let mut rows = vec![
        number_row(),
        vec![
            key('@'),
            key('#'),
            key('$'),
            key('_'),
            key('&'),
            key('-'),
            key('+'),
            key('('),
            key(')'),
            key('/'),
        ],
    ];
    if with_number_row {
        rows.push(vec![
            key('~'),
            key('`'),
            key('|'),
            key('\u{2022}'),
            key('\u{221A}'),
            key('\u{00F7}'),
            key('\u{00D7}'),
            key('{'),
            key('}'),
            key('\\'),
        ]);
    }
    rows.push(vec![
        KeySpec::special(key_code::MODE_MORE_SYMBOLS, "=\\<", 1.45),
        key('*'),
        key('"'),
        key('\''),
        key(':'),
        key(';'),
        key('!'),
        key('?'),
        KeySpec::special(key_code::MODE_EMOJI, "\u{1F600}", 1.0),
        KeySpec::special(key_code::BACKSPACE, "\u{232B}", 1.45),
    ]);
    rows.push(symbol_bottom_row(key_code::MODE_ALPHA, "ABC"));
    rows
}

fn more_symbol_rows(with_number_row: bool) -> Vec<Vec<KeySpec>> {
    let mut rows = Vec::new();
    if with_number_row {
        rows.push(number_row());
    }
    rows.push(vec![
        key('~'),
        key('`'),
        key('|'),
        key('\u{2022}'),
        key('\u{221A}'),
        key('\u{03C0}'),
        key('\u{00F7}'),
        key('\u{00D7}'),
        key('\u{00A7}'),
        key('\u{2206}'),
    ]);
    rows.push(vec![
        key('\u{00A3}'),
        key('\u{20AC}'),
        key('\u{00A5}'),
        key('^'),
        key('\u{00B0}'),
        key('='),
        key('{'),
        key('}'),
        key('\\'),
        key('%'),
    ]);
    rows.push(vec![
        KeySpec {
            hold_action: HoldAction::Clipboard,
            ..KeySpec::special(key_code::MODE_SYMBOLS, "?123", 1.45)
        },
        key('['),
        key(']'),
        key('<'),
        key('>'),
        key('\u{00A9}'),
        key('\u{00AE}'),
        key('\u{2122}'),
        KeySpec::special(key_code::MODE_EMOJI, "\u{1F600}", 1.0),
        KeySpec::special(key_code::BACKSPACE, "\u{232B}", 1.45),
    ]);
    rows.push(vec![
        KeySpec {
            hold_action: HoldAction::Clipboard,
            ..KeySpec::special(key_code::MODE_ALPHA, "ABC", 1.4)
        },
        key('<'),
        KeySpec::space("Spasi"),
        key('>'),
        KeySpec::accent_enter(),
    ]);
    rows
}

fn emoji_rows(with_number_row: bool) -> Vec<Vec<KeySpec>> {
    // Everyday faces/gestures/objects, single codepoints (plus VS16 on
    // the heart) so every key stays one tap = one committed grapheme.
    let emojis: [&str; 30] = [
        "\u{1F600}",
        "\u{1F601}",
        "\u{1F602}",
        "\u{1F923}",
        "\u{1F60A}",
        "\u{1F60D}",
        "\u{1F618}",
        "\u{1F60E}",
        "\u{1F914}",
        "\u{1F634}",
        "\u{1F62D}",
        "\u{1F621}",
        "\u{1F970}",
        "\u{1F60B}",
        "\u{1F917}",
        "\u{1F60F}",
        "\u{1F644}",
        "\u{1F62C}",
        "\u{1F92F}",
        "\u{1F631}",
        "\u{1F44D}",
        "\u{1F44E}",
        "\u{1F44F}",
        "\u{1F64F}",
        "\u{1F4AA}",
        "\u{1F525}",
        "\u{2764}\u{FE0F}",
        "\u{2728}",
        "\u{2B50}",
        "\u{1F389}",
    ];
    let mut rows = Vec::new();
    if with_number_row {
        rows.push(number_row());
    }
    for chunk in emojis.chunks(10) {
        rows.push(chunk.iter().map(|e| emoji_key(e)).collect());
    }
    rows.push(vec![
        KeySpec {
            hold_action: HoldAction::Clipboard,
            ..KeySpec::special(key_code::MODE_ALPHA, "ABC", 1.4)
        },
        KeySpec::comma_key(),
        KeySpec::space("Spasi"),
        key('.'),
        KeySpec::accent_enter(),
    ]);
    rows
}

fn numeric_rows() -> Vec<Vec<KeySpec>> {
    vec![
        vec![
            key('1'),
            key('2'),
            key('3'),
            KeySpec {
                is_special: true,
                ..key('-')
            },
        ],
        vec![
            key('4'),
            key('5'),
            key('6'),
            KeySpec {
                is_special: true,
                ..key('+')
            },
        ],
        vec![
            key('7'),
            key('8'),
            key('9'),
            KeySpec::special(key_code::BACKSPACE, "\u{232B}", 1.0),
        ],
        vec![key('*'), key('0'), key('.'), KeySpec::accent_enter()],
    ]
}

pub fn rows_for(mode: KeyboardMode, show_number_row: bool) -> Vec<Vec<KeySpec>> {
    match mode {
        KeyboardMode::Alpha => {
            let mut rows = Vec::new();
            if show_number_row {
                rows.push(number_row());
                rows.push(alpha_top_symbols());
            } else {
                rows.push(alpha_top_numbers());
            }
            rows.extend(alpha_lower_rows());
            rows
        }
        KeyboardMode::Symbols => symbol_rows(show_number_row),
        KeyboardMode::MoreSymbols => more_symbol_rows(show_number_row),
        KeyboardMode::Numeric => numeric_rows(),
        KeyboardMode::Emoji => emoji_rows(show_number_row),
    }
}

/// Packed wire format for the JNI shell: rows joined by `\u{1E}`, keys by
/// `\u{1F}`, fields by `\u{1D}`, long-press options by `\u{1C}`. Control
/// characters never occur in key labels, so no escaping is needed.
/// Fields per key: code, label, weight, is_special(0/1), is_accent(0/1),
/// hint (empty = none), hold_action ordinal, long-press options.
pub fn pack_rows(rows: &[Vec<KeySpec>]) -> String {
    let mut out = String::new();
    for (ri, row) in rows.iter().enumerate() {
        if ri > 0 {
            out.push('\u{1E}');
        }
        for (ki, spec) in row.iter().enumerate() {
            if ki > 0 {
                out.push('\u{1F}');
            }
            out.push_str(&spec.code.to_string());
            out.push('\u{1D}');
            out.push_str(&spec.label);
            out.push('\u{1D}');
            out.push_str(&spec.weight.to_string());
            out.push('\u{1D}');
            out.push_str(if spec.is_special { "1" } else { "0" });
            out.push('\u{1D}');
            out.push_str(if spec.is_accent { "1" } else { "0" });
            out.push('\u{1D}');
            out.push_str(spec.hint.as_deref().unwrap_or(""));
            out.push('\u{1D}');
            out.push_str(&(spec.hold_action as i32).to_string());
            out.push('\u{1D}');
            out.push_str(&spec.long_press_options.join("\u{1C}"));
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn top_row_long_press_switches_between_numbers_and_symbols() {
        let without = rows_for(KeyboardMode::Alpha, false);
        assert_eq!(without.len(), 4);
        let hints: Vec<Option<String>> = without[0].iter().map(|k| k.hint.clone()).collect();
        assert_eq!(
            hints,
            ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
                .iter()
                .map(|s| Some(s.to_string()))
                .collect::<Vec<_>>()
        );

        let with = rows_for(KeyboardMode::Alpha, true);
        assert_eq!(with.len(), 5);
        let hints: Vec<Option<String>> = with[1].iter().map(|k| k.hint.clone()).collect();
        assert_eq!(
            hints,
            ["%", "^", "~", "=", "[", "]", "<", ">", "{", "}"]
                .iter()
                .map(|s| Some(s.to_string()))
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn bottom_row_keys_have_expected_hold_actions() {
        let rows = rows_for(KeyboardMode::Alpha, false);
        let bottom = rows.last().unwrap();
        let sym = bottom
            .iter()
            .find(|k| k.code == key_code::MODE_SYMBOLS)
            .unwrap();
        let comma = bottom.iter().find(|k| k.code == ',' as i32).unwrap();
        let space = bottom.iter().find(|k| k.code == key_code::SPACE).unwrap();
        assert_eq!(sym.hold_action, HoldAction::Clipboard);
        assert_eq!(comma.hold_action, HoldAction::Settings);
        assert_eq!(space.hold_action, HoldAction::Voice);
    }

    #[test]
    fn emoji_layout_matches_alpha_row_counts_and_is_reachable() {
        for show_number_row in [false, true] {
            assert_eq!(
                rows_for(KeyboardMode::Emoji, show_number_row).len(),
                rows_for(KeyboardMode::Alpha, show_number_row).len()
            );
            let bottom = rows_for(KeyboardMode::Emoji, show_number_row)
                .last()
                .unwrap()
                .clone();
            assert!(bottom.iter().any(|k| k.code == key_code::MODE_ALPHA));
        }
        for mode in [KeyboardMode::Symbols, KeyboardMode::MoreSymbols] {
            let rows = rows_for(mode, false);
            assert!(rows
                .iter()
                .flatten()
                .any(|k| k.code == key_code::MODE_EMOJI));
        }
        let emoji_rows = rows_for(KeyboardMode::Emoji, false);
        let emoji_labels: Vec<&str> = emoji_rows
            .iter()
            .flatten()
            .filter(|k| k.code > 0)
            .map(|k| k.label.as_str())
            .collect();
        assert!(emoji_labels.iter().any(|l| l.contains('\u{1F600}')));
    }

    #[test]
    fn symbol_and_alpha_layouts_maintain_matching_row_counts() {
        assert_eq!(
            rows_for(KeyboardMode::Alpha, false).len(),
            rows_for(KeyboardMode::Symbols, false).len()
        );
        assert_eq!(
            rows_for(KeyboardMode::Alpha, true).len(),
            rows_for(KeyboardMode::Symbols, true).len()
        );
    }
}
