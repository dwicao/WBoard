//! Opt-in locally learned word lexicon: parse/validate/prune/serialize the
//! private `user_lexicon.tsv` content. File IO stays in the Android shell;
//! all content rules live here. Ported 1:1 from `UserLexiconStore`.

pub const MAX_ENTRIES: usize = 500;

/// Insertion-ordered word -> count list (mirrors Kotlin `LinkedHashMap`:
/// re-putting a key keeps its original position).
#[derive(Debug, Default)]
pub struct UserLexicon {
    entries: Vec<(String, i32)>,
}

impl UserLexicon {
    pub fn parse(text: &str) -> UserLexicon {
        let mut lexicon = UserLexicon::default();
        for raw_line in text.lines() {
            let Some(tab) = raw_line.find('\t') else {
                continue;
            };
            if tab == 0 {
                continue;
            }
            let word = raw_line[..tab].trim().to_lowercase();
            let count: i32 = raw_line[tab + 1..].trim().parse().unwrap_or(0);
            if word.chars().count() >= 2 && count > 0 {
                lexicon.put(word, count);
            }
        }
        lexicon
    }

    fn put(&mut self, word: String, count: i32) {
        if let Some(existing) = self.entries.iter_mut().find(|(w, _)| *w == word) {
            existing.1 = count;
        } else {
            self.entries.push((word, count));
        }
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    pub fn get(&self, word: &str) -> Option<i32> {
        self.entries
            .iter()
            .find(|(w, _)| w == word)
            .map(|(_, c)| *c)
    }

    pub fn entries(&self) -> &[(String, i32)] {
        &self.entries
    }

    /// Validates and records one learned word, pruning to `MAX_ENTRIES`
    /// by count (stable, like the Kotlin `sortedByDescending`).
    /// Returns `false` when the word is invalid and nothing changed.
    pub fn record_word(&mut self, word: &str) -> bool {
        let clean = word.trim().to_lowercase();
        let len = clean.chars().count();
        if !(2..=36).contains(&len) {
            return false;
        }
        if !clean.chars().all(|c| c.is_alphabetic() || c == '-') {
            return false;
        }
        let next = self.get(&clean).unwrap_or(0) + 1;
        self.put(clean, next);
        if self.entries.len() > MAX_ENTRIES {
            let mut sorted = self.entries.clone();
            // Rust's sort_by is stable, matching Kotlin's sortedByDescending.
            sorted.sort_by(|a, b| b.1.cmp(&a.1));
            sorted.truncate(MAX_ENTRIES);
            self.entries = sorted;
        }
        true
    }

    pub fn serialize(&self) -> String {
        let mut out = String::new();
        for (word, count) in &self.entries {
            out.push_str(word);
            out.push('\t');
            out.push_str(&count.to_string());
            out.push('\n');
        }
        out
    }
}

/// Records `word` into the TSV `text`; returns the new TSV content, or an
/// empty string when the word is invalid (shell then skips the write, same
/// as the Kotlin early return).
pub fn record_word_in_tsv(text: &str, word: &str) -> String {
    let mut lexicon = UserLexicon::parse(text);
    if lexicon.record_word(word) {
        lexicon.serialize()
    } else {
        String::new()
    }
}

pub const MAX_PAIR_ENTRIES: usize = 2000;

/// Insertion-ordered (previous, word) -> count list for personal bigram
/// learning, serialized as `prev\tword\tcount` lines in its own private
/// file (`user_bigrams.tsv`), separate from the unigram lexicon.
#[derive(Debug, Default)]
pub struct UserBigramLexicon {
    entries: Vec<((String, String), i32)>,
}

fn valid_pair_word(word: &str) -> bool {
    let len = word.chars().count();
    (2..=36).contains(&len) && word.chars().all(|c| c.is_alphabetic() || c == '-')
}

impl UserBigramLexicon {
    pub fn parse(text: &str) -> UserBigramLexicon {
        let mut lexicon = UserBigramLexicon::default();
        for raw_line in text.lines() {
            let parts: Vec<&str> = raw_line.split('\t').collect();
            if parts.len() < 3 {
                continue;
            }
            let prev = parts[0].trim().to_lowercase();
            let word = parts[1].trim().to_lowercase();
            let count: i32 = parts[2].trim().parse().unwrap_or(0);
            if valid_pair_word(&prev) && valid_pair_word(&word) && count > 0 {
                lexicon.put((prev, word), count);
            }
        }
        lexicon
    }

    fn put(&mut self, pair: (String, String), count: i32) {
        if let Some(existing) = self.entries.iter_mut().find(|(p, _)| *p == pair) {
            existing.1 = count;
        } else {
            self.entries.push((pair, count));
        }
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    pub fn get(&self, prev: &str, word: &str) -> Option<i32> {
        self.entries
            .iter()
            .find(|((p, w), _)| p == prev && w == word)
            .map(|(_, c)| *c)
    }

    pub fn entries(&self) -> &[((String, String), i32)] {
        &self.entries
    }

    /// Records one observed pair, pruning to `MAX_PAIR_ENTRIES` by count.
    /// Returns `false` when either word is invalid.
    pub fn record_pair(&mut self, prev: &str, word: &str) -> bool {
        let prev_clean = prev.trim().to_lowercase();
        let word_clean = word.trim().to_lowercase();
        if !valid_pair_word(&prev_clean) || !valid_pair_word(&word_clean) {
            return false;
        }
        let next = self.get(&prev_clean, &word_clean).unwrap_or(0) + 1;
        self.put((prev_clean, word_clean), next);
        if self.entries.len() > MAX_PAIR_ENTRIES {
            let mut sorted = self.entries.clone();
            sorted.sort_by(|a, b| b.1.cmp(&a.1));
            sorted.truncate(MAX_PAIR_ENTRIES);
            self.entries = sorted;
        }
        true
    }

    pub fn serialize(&self) -> String {
        let mut out = String::new();
        for ((prev, word), count) in &self.entries {
            out.push_str(prev);
            out.push('\t');
            out.push_str(word);
            out.push('\t');
            out.push_str(&count.to_string());
            out.push('\n');
        }
        out
    }
}

/// Records a pair into the TSV `text`; empty string when invalid.
pub fn record_pair_in_tsv(text: &str, prev: &str, word: &str) -> String {
    let mut lexicon = UserBigramLexicon::parse(text);
    if lexicon.record_pair(prev, word) {
        lexicon.serialize()
    } else {
        String::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_valid_lines_and_skips_junk() {
        let lexicon = UserLexicon::parse("satu\t3\nx\t9\ndua\t0\n\ntiga\tbukanangka\nempat\t2\n");
        assert_eq!(lexicon.len(), 2);
        assert_eq!(lexicon.get("satu"), Some(3));
        assert_eq!(lexicon.get("empat"), Some(2));
    }

    #[test]
    fn records_and_serializes_with_counts() {
        let out = record_word_in_tsv("satu\t3\n", "Dua");
        assert_eq!(out, "satu\t3\ndua\t1\n");
        let out = record_word_in_tsv(&out, "dua");
        assert_eq!(out, "satu\t3\ndua\t2\n");
    }

    #[test]
    fn invalid_words_are_rejected() {
        assert!(record_word_in_tsv("", "a").is_empty());
        assert!(record_word_in_tsv("", "abc123").is_empty());
        assert!(record_word_in_tsv("", &"a".repeat(37)).is_empty());
    }

    #[test]
    fn parses_bigram_pairs_and_skips_junk() {
        let lexicon = UserBigramLexicon::parse(
            "sudah\tmakan\t3\nx\tmakan\t9\ndua\t0\n\ntiga\tbukan\tangka\n",
        );
        assert_eq!(lexicon.len(), 1);
        assert_eq!(lexicon.get("sudah", "makan"), Some(3));
    }

    #[test]
    fn records_bigram_pairs_and_serializes() {
        let out = record_pair_in_tsv("sudah\tmakan\t1\n", "SUDAH", "Minum");
        assert_eq!(out, "sudah\tmakan\t1\nsudah\tminum\t1\n");
        let out = record_pair_in_tsv(&out, "sudah", "makan");
        assert_eq!(out, "sudah\tmakan\t2\nsudah\tminum\t1\n");
        assert!(record_pair_in_tsv("", "a", "makan").is_empty());
        assert!(record_pair_in_tsv("", "sudah", "makan9").is_empty());
    }

    #[test]
    fn prunes_to_max_entries_keeping_highest_counts() {
        let mut text = String::new();
        for i in 0..MAX_ENTRIES {
            text.push_str(&format!("kata{i}\t{}\n", i + 1));
        }
        let out = record_word_in_tsv(&text, "baru");
        let lexicon = UserLexicon::parse(&out);
        assert_eq!(lexicon.len(), MAX_ENTRIES);
        // Stable descending sort keeps insertion order among equal counts:
        // kata0 (count 1, inserted first) survives the cut, while the
        // just-recorded "baru" (count 1, inserted last) is the one dropped —
        // exactly what the Kotlin LinkedHashMap + sortedByDescending did.
        assert_eq!(lexicon.get("kata0"), Some(1));
        assert_eq!(lexicon.get("baru"), None);
        assert_eq!(lexicon.get("kata499"), Some(500));
    }
}
