//! Strictly in-memory (RAM-only) clipboard history for the current IME
//! session. Never persisted to disk; sensitive clips are skipped.
//! Ported 1:1 from `ClipboardHistoryStore`.

use std::collections::{HashSet, VecDeque};

pub const DEFAULT_MAX_ITEMS: usize = 15;
pub const MAX_CLIP_CHARS: usize = 4096;

pub struct ClipboardHistoryStore {
    max_items: usize,
    entries: VecDeque<String>,
    pinned: HashSet<String>,
}

impl ClipboardHistoryStore {
    pub fn new(max_items: usize) -> ClipboardHistoryStore {
        ClipboardHistoryStore {
            max_items,
            entries: VecDeque::with_capacity(max_items),
            pinned: HashSet::new(),
        }
    }

    pub fn record_clip(&mut self, raw_text: Option<&str>, is_sensitive: bool) -> bool {
        if is_sensitive {
            return false;
        }
        let text = match raw_text {
            Some(t) if !t.trim().is_empty() && t.chars().count() <= MAX_CLIP_CHARS => t,
            _ => return false,
        };
        if let Some(pos) = self.entries.iter().position(|e| e == text) {
            self.entries.remove(pos);
        }
        self.entries.push_front(text.to_string());
        while self.entries.len() > self.max_items {
            // Evict the oldest unpinned entry; pinned clips survive
            // capacity pressure (they are dropped only via unpin+evict
            // or an explicit remove).
            let victim = self.entries.iter().rposition(|e| !self.pinned.contains(e));
            match victim {
                Some(pos) => {
                    self.entries.remove(pos);
                }
                None => break,
            }
        }
        true
    }

    /// Items in display order: pinned clips first (most recent first
    /// within each group), then the rest most-recent-first.
    pub fn items(&self) -> Vec<String> {
        let mut out: Vec<String> = Vec::with_capacity(self.entries.len());
        out.extend(
            self.entries
                .iter()
                .filter(|e| self.pinned.contains(*e))
                .cloned(),
        );
        out.extend(
            self.entries
                .iter()
                .filter(|e| !self.pinned.contains(*e))
                .cloned(),
        );
        out
    }

    pub fn is_pinned(&self, text: &str) -> bool {
        self.pinned.contains(text)
    }

    pub fn pinned_set(&self) -> &HashSet<String> {
        &self.pinned
    }

    /// Toggles the pinned flag; returns the new state. Unknown clips
    /// cannot be pinned and return `false`.
    pub fn toggle_pin(&mut self, text: &str) -> bool {
        if !self.entries.iter().any(|e| e == text) {
            return false;
        }
        if self.pinned.remove(text) {
            false
        } else {
            self.pinned.insert(text.to_string());
            true
        }
    }

    pub fn remove(&mut self, text: &str) {
        if let Some(pos) = self.entries.iter().position(|e| e == text) {
            self.entries.remove(pos);
        }
        self.pinned.remove(text);
    }

    /// Clears every unpinned clip; pinned clips intentionally survive
    /// (the panel's "clear" action keeps user-pinned items, matching
    /// other keyboards). Pinned items are dropped by unpinning then
    /// clearing, or by removing them individually.
    pub fn clear(&mut self) {
        self.entries.retain(|e| self.pinned.contains(e));
    }
}

/// Length-prefixed wire format for the JNI shell. Each record is
/// `<pinned 0|1><char-count>:<text>` concatenated with no separator, so
/// clip text may contain any characters (including `\u{1F}`, newlines
/// and colons) without corrupting the channel. Counts are Unicode
/// scalar values; the Kotlin side counts code points the same way.
pub fn pack_items(items: &[String], pinned: &HashSet<String>) -> String {
    let mut out = String::new();
    for item in items {
        out.push(if pinned.contains(item) { '1' } else { '0' });
        out.push_str(&item.chars().count().to_string());
        out.push(':');
        out.push_str(item);
    }
    out
}

pub fn unpack_items(packed: &str) -> Vec<(String, bool)> {
    let chars: Vec<char> = packed.chars().collect();
    let mut out = Vec::new();
    let mut i = 0usize;
    while i < chars.len() {
        let is_pinned = chars[i] == '1';
        i += 1;
        let mut count: usize = 0;
        let mut saw_digit = false;
        while i < chars.len() && chars[i].is_ascii_digit() {
            count = count * 10 + (chars[i] as usize - '0' as usize);
            saw_digit = true;
            i += 1;
        }
        if !saw_digit || i >= chars.len() || chars[i] != ':' {
            break;
        }
        i += 1;
        if i + count > chars.len() {
            break;
        }
        let text: String = chars[i..i + count].iter().collect();
        out.push((text, is_pinned));
        i += count;
    }
    out
}

/// Extracts a high-value one-tap paste candidate from a fresh clipboard item:
/// - `"otp"` for standalone 4-8 digit verification codes
/// - `"url"` for http/https URLs
/// - `"phone"` for phone numbers (9-15 digits)
///
/// Returns `Some((kind, value))` or `None`.
pub fn extract_smart_chip(raw_text: &str) -> Option<(&'static str, String)> {
    let trimmed = raw_text.trim();
    if trimmed.is_empty() || trimmed.chars().count() > 512 {
        return None;
    }

    // 1. Direct URL (or first URL token in text)
    for token in trimmed.split_whitespace() {
        let lower = token.to_ascii_lowercase();
        if lower.starts_with("https://") || lower.starts_with("http://") {
            let cleaned = token.trim_end_matches(['.', ',', ';', ')', ']', '!', '?']);
            if cleaned.len() > 10 {
                return Some(("url", cleaned.to_string()));
            }
        }
    }

    // 2. OTP code: whole clip is 4-8 digits, or text mentions otp/kode/code/verifikasi
    if (4..=8).contains(&trimmed.len()) && trimmed.bytes().all(|b| b.is_ascii_digit()) {
        return Some(("otp", trimmed.to_string()));
    }
    let lower_all = trimmed.to_lowercase();
    let looks_like_otp_msg = lower_all.contains("otp")
        || lower_all.contains("kode")
        || lower_all.contains("code")
        || lower_all.contains("verifikasi")
        || lower_all.contains("pin");
    if looks_like_otp_msg {
        for raw_tok in trimmed.split(|c: char| !c.is_ascii_digit()) {
            if (4..=8).contains(&raw_tok.len()) {
                return Some(("otp", raw_tok.to_string()));
            }
        }
    }

    // 3. Phone number (standalone or mostly phone chars, 9-15 digits)
    let compact: String = trimmed
        .chars()
        .filter(|c| c.is_ascii_digit() || *c == '+')
        .collect();
    let only_phone_chars = trimmed
        .chars()
        .all(|c| c.is_ascii_digit() || matches!(c, '+' | '-' | ' ' | '(' | ')'));
    let digit_count = compact.bytes().filter(|b| b.is_ascii_digit()).count();
    if only_phone_chars && (9..=15).contains(&digit_count) {
        return Some(("phone", compact));
    }

    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_clips_in_mru_order_and_skips_sensitive() {
        let mut store = ClipboardHistoryStore::new(3);
        assert!(store.record_clip(Some("halo dunia"), false));
        assert!(!store.record_clip(Some("super-secret-password"), true));
        assert!(store.record_clip(Some("kedua"), false));
        assert!(store.record_clip(Some("ketiga"), false));
        assert!(store.record_clip(Some("keempat"), false));

        assert_eq!(store.items(), vec!["keempat", "ketiga", "kedua"]);

        // Re-copying moves item to top without duplicating
        assert!(store.record_clip(Some("kedua"), false));
        assert_eq!(store.items(), vec!["kedua", "keempat", "ketiga"]);
    }

    #[test]
    fn clear_removes_all_clips() {
        let mut store = ClipboardHistoryStore::new(DEFAULT_MAX_ITEMS);
        assert!(store.record_clip(Some("satu"), false));
        store.clear();
        assert!(store.items().is_empty());
    }

    #[test]
    fn pinned_items_sort_first_survive_clear_and_capacity() {
        let mut store = ClipboardHistoryStore::new(3);
        assert!(store.record_clip(Some("satu"), false));
        assert!(store.record_clip(Some("dua"), false));
        assert!(store.record_clip(Some("tiga"), false));
        assert!(store.toggle_pin("satu"));
        assert!(store.is_pinned("satu"));
        assert!(!store.toggle_pin("tidak-ada"));
        assert_eq!(store.items(), vec!["satu", "tiga", "dua"]);

        // New clips evict the oldest unpinned entry, never the pinned one.
        assert!(store.record_clip(Some("empat"), false));
        assert_eq!(store.items(), vec!["satu", "empat", "tiga"]);

        // Clear drops unpinned clips but keeps pinned ones.
        store.clear();
        assert_eq!(store.items(), vec!["satu"]);

        // Unpinning then clearing empties the store.
        assert!(!store.toggle_pin("satu"));
        store.clear();
        assert!(store.items().is_empty());
    }

    #[test]
    fn pack_unpack_round_trips_separator_and_control_chars() {
        let items = vec![
            "halo\u{1F}dunia".to_string(),
            "baris satu\nbaris dua".to_string(),
            "jam 12:30".to_string(),
            "emoji 😀🔥".to_string(),
            "0:palsu".to_string(),
        ];
        let mut pinned = HashSet::new();
        pinned.insert("emoji 😀🔥".to_string());
        let packed = pack_items(&items, &pinned);
        let unpacked = unpack_items(&packed);
        assert_eq!(unpacked.len(), items.len());
        for (index, item) in items.iter().enumerate() {
            assert_eq!(&unpacked[index].0, item);
            assert_eq!(unpacked[index].1, pinned.contains(item));
        }
        assert!(unpack_items("").is_empty());
        assert!(unpack_items("bukan-format").is_empty());
    }

    #[test]
    fn blank_and_oversized_clips_are_rejected() {
        let mut store = ClipboardHistoryStore::new(DEFAULT_MAX_ITEMS);
        assert!(!store.record_clip(Some("   "), false));
        assert!(!store.record_clip(None, false));
        let huge = "x".repeat(MAX_CLIP_CHARS + 1);
        assert!(!store.record_clip(Some(&huge), false));
        assert!(store.items().is_empty());
    }

    #[test]
    fn extract_smart_chip_detects_otp_url_and_phone() {
        assert_eq!(
            extract_smart_chip("482910"),
            Some(("otp", "482910".to_string()))
        );
        assert_eq!(
            extract_smart_chip("Kode OTP kamu adalah 739201. Jangan bagikan."),
            Some(("otp", "739201".to_string()))
        );
        assert_eq!(
            extract_smart_chip("cek https://github.com/dwicao/WBoard."),
            Some(("url", "https://github.com/dwicao/WBoard".to_string()))
        );
        assert_eq!(
            extract_smart_chip("+62 812-3456-7890"),
            Some(("phone", "+6281234567890".to_string()))
        );
        assert_eq!(extract_smart_chip("halo apa kabar"), None);
    }
}
