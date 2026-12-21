//! Indonesian voice dictation post-processor, ported 1:1 from
//! `IndonesianVoicePostProcessor`. The Kotlin regex passes are implemented
//! as explicit scans with identical semantics:
//! - `(?i)\b<phrase>\b` -> " <symbol> " (word char = `[A-Za-z0-9_]`)
//! - `[ \t]+([.,?!:;])` -> `$1`
//! - `([.,?!:;])([^\s\p{Punct}])` -> `$1 $2`
//! - `[ \t]*\n[ \t]*` -> "\n`
//! - `[ \t]{2,}` -> " "
//! then trimming and sentence-start capitalization.

const MULTI_WORD_PUNCTUATION: [(&str, &str); 6] = [
    ("tanda tanya", "?"),
    ("tanda seru", "!"),
    ("titik dua", ":"),
    ("titik koma", ";"),
    ("baris baru", "\n"),
    ("paragraf baru", "\n\n"),
];

const SINGLE_WORD_PUNCTUATION: [(&str, &str); 2] = [("titik", "."), ("koma", ",")];

fn is_word_char(c: char) -> bool {
    c.is_ascii_alphanumeric() || c == '_'
}

fn is_sentence_punct(c: char) -> bool {
    matches!(c, '.' | ',' | '?' | '!' | ':' | ';')
}

/// Replaces every case-insensitive, word-boundary-delimited occurrence of
/// `phrase` with `" <symbol> "`, left to right, non-overlapping — the same
/// result as Kotlin `Regex("""(?i)\b<phrase>\b""").replace(text) { " $symbol " }`.
fn replace_phrase(text: &str, phrase: &str, symbol: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let phrase_chars: Vec<char> = phrase.chars().collect();
    if phrase_chars.is_empty() || phrase_chars.len() > chars.len() {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    let mut i = 0usize;
    while i < chars.len() {
        let matches_here = i + phrase_chars.len() <= chars.len()
            && chars[i..i + phrase_chars.len()]
                .iter()
                .zip(phrase_chars.iter())
                .all(|(a, b)| a.eq_ignore_ascii_case(b));
        if matches_here {
            let before_ok = i == 0 || !is_word_char(chars[i - 1]);
            let after_idx = i + phrase_chars.len();
            let after_ok = after_idx >= chars.len() || !is_word_char(chars[after_idx]);
            if before_ok && after_ok {
                out.push(' ');
                out.push_str(symbol);
                out.push(' ');
                i = after_idx;
                continue;
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

/// `[ \t]+([.,?!:;])` -> `$1`: drops a run of spaces/tabs that directly
/// precedes sentence punctuation.
fn remove_space_before_punct(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut i = 0usize;
    while i < chars.len() {
        if chars[i] == ' ' || chars[i] == '\t' {
            let mut j = i;
            while j < chars.len() && (chars[j] == ' ' || chars[j] == '\t') {
                j += 1;
            }
            if j < chars.len() && is_sentence_punct(chars[j]) {
                // Drop the whole run; the punctuation is emitted next round.
                i = j;
                continue;
            }
            out.extend(&chars[i..j]);
            i = j;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}

/// `([.,?!:;])([^\s.,?!:;])` -> `$1 $2`: inserts a space after sentence
/// punctuation when a non-space, non-punctuation char follows directly.
fn space_after_punct(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    for (idx, ch) in chars.iter().enumerate() {
        out.push(*ch);
        if is_sentence_punct(*ch) {
            if let Some(&next) = chars.get(idx + 1) {
                if !next.is_whitespace() && !is_sentence_punct(next) {
                    out.push(' ');
                }
            }
        }
    }
    out
}

/// `[ \t]*\n[ \t]*` -> `\n`.
fn tidy_newlines(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out: Vec<char> = Vec::with_capacity(chars.len());
    for ch in chars {
        if ch == '\n' {
            while matches!(out.last(), Some(' ') | Some('\t')) {
                out.pop();
            }
            out.push('\n');
        } else if (ch == ' ' || ch == '\t') && matches!(out.last(), Some('\n')) {
            // Skip spaces/tabs immediately after a newline.
            continue;
        } else {
            out.push(ch);
        }
    }
    out.into_iter().collect()
}

/// `[ \t]{2,}` -> ` `.
fn collapse_spaces(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut run = 0usize;
    for ch in text.chars() {
        if ch == ' ' || ch == '\t' {
            run += 1;
            if run == 1 {
                out.push(' ');
            }
        } else {
            run = 0;
            out.push(ch);
        }
    }
    out
}

fn capitalize_after_sentence_ends(input: &str, capitalize_start: bool) -> String {
    let mut out = String::with_capacity(input.len());
    let mut cap_next = capitalize_start;
    for ch in input.chars() {
        if cap_next && ch.is_alphabetic() {
            cap_next = false;
            out.extend(ch.to_uppercase());
        } else {
            if matches!(ch, '.' | '?' | '!' | '\n') {
                cap_next = true;
            } else if !ch.is_whitespace() {
                cap_next = false;
            }
            out.push(ch);
        }
    }
    out
}

pub fn process(
    raw_text: &str,
    apply_punctuation_commands: bool,
    capitalize_first: bool,
) -> String {
    let trimmed = raw_text.trim();
    if trimmed.is_empty() {
        return String::new();
    }

    let mut text = trimmed.to_string();
    if apply_punctuation_commands {
        for (phrase, symbol) in MULTI_WORD_PUNCTUATION {
            text = replace_phrase(&text, phrase, symbol);
        }
        for (word, symbol) in SINGLE_WORD_PUNCTUATION {
            text = replace_phrase(&text, word, symbol);
        }
        text = remove_space_before_punct(&text);
        text = space_after_punct(&text);
        text = tidy_newlines(&text);
        text = collapse_spaces(&text);
        text = text.trim().to_string();
    }

    capitalize_after_sentence_ends(&text, capitalize_first)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_indonesian_punctuation_commands() {
        let out = process(
            "halo koma apa kabar tanda tanya baik titik terima kasih tanda seru",
            true,
            true,
        );
        assert_eq!(out, "Halo, apa kabar? Baik. Terima kasih!");
    }

    #[test]
    fn handles_newline_command() {
        let out = process(
            "baris pertama baris baru baris kedua",
            true,
            true,
        );
        assert_eq!(out, "Baris pertama\nBaris kedua");
    }

    #[test]
    fn leaves_words_untouched_when_punctuation_commands_disabled() {
        let out = process("titik koma", false, false);
        assert_eq!(out, "titik koma");
    }

    #[test]
    fn does_not_replace_inside_larger_words() {
        // \b must protect words merely containing the command words.
        let out = process("titiknya komanya sekali", true, false);
        assert_eq!(out, "titiknya komanya sekali");
    }

    #[test]
    fn punctuation_matching_is_case_insensitive() {
        let out = process("APA KABAR TANDA TANYA", true, false);
        assert_eq!(out, "APA KABAR?");
    }
}
