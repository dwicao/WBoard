//! Strictly in-memory (RAM-only) clipboard history for the current IME
//! session. Never persisted to disk; sensitive clips are skipped.
//! Ported 1:1 from `ClipboardHistoryStore`.

use std::collections::VecDeque;

pub const DEFAULT_MAX_ITEMS: usize = 15;
pub const MAX_CLIP_CHARS: usize = 4096;

pub struct ClipboardHistoryStore {
    max_items: usize,
    entries: VecDeque<String>,
}

impl ClipboardHistoryStore {
    pub fn new(max_items: usize) -> ClipboardHistoryStore {
        ClipboardHistoryStore {
            max_items,
            entries: VecDeque::with_capacity(max_items),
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
            self.entries.pop_back();
        }
        true
    }

    pub fn items(&self) -> Vec<String> {
        self.entries.iter().cloned().collect()
    }

    pub fn remove(&mut self, text: &str) {
        if let Some(pos) = self.entries.iter().position(|e| e == text) {
            self.entries.remove(pos);
        }
    }

    pub fn clear(&mut self) {
        self.entries.clear();
    }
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
    fn blank_and_oversized_clips_are_rejected() {
        let mut store = ClipboardHistoryStore::new(DEFAULT_MAX_ITEMS);
        assert!(!store.record_clip(Some("   "), false));
        assert!(!store.record_clip(None, false));
        let huge = "x".repeat(MAX_CLIP_CHARS + 1);
        assert!(!store.record_clip(Some(&huge), false));
        assert!(store.items().is_empty());
    }
}
