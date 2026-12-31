//! High-speed, low-memory, 100% on-device Indonesian text prediction.
//! Ported 1:1 from `IndonesianPredictionEngine`:
//! - compact arena Trie with Best-First Top-K prefix retrieval
//! - next-word bigram prediction (also ranks prefix completions by context)
//! - dynamic Indonesian clitic/suffix completion (-nya, -ku, -mu, ...)
//! - shorthand expansion (yg -> yang, tdk -> tidak, ...)
//! - QWERTY-proximity weighted Damerau-Levenshtein typo correction
//! - optional learned-word boosting

use std::cell::RefCell;
use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap, HashSet};
use std::sync::Arc;

const BASE_USER_FREQ: i32 = 650;
const FUZZY_MIN_FREQ: i32 = 220;
const AUTO_COMMIT_MAX_DIST: f64 = 1.15;
const MAX_BEST_FIRST_VISITS: usize = 3000;
const BIGRAM_BOOST_MULTIPLIER: i32 = 6;
const TRIGRAM_BOOST: i32 = 3;
/// Personal (user-taught) bigram followers: each observed use scores
/// this much, so one use ranks below strong base bigrams (~900) while
/// a phrase the user repeats a few times rises above them — but stays
/// below boosted trigram evidence (950 * TRIGRAM_BOOST).
const PERSONAL_BIGRAM_BOOST: i32 = 600;
const MAX_USER_BIGRAM_CONTEXTS: usize = 1024;
const MAX_USER_BIGRAM_FOLLOWERS: usize = 16;
const MAX_BIGRAM_FOLLOWERS: usize = 12;
const MAX_TRIGRAM_FOLLOWERS: usize = 12;
const TOP_WORDS_LIMIT: usize = 300;

const INDONESIAN_CLITICS: [&str; 7] = ["nya", "ku", "mu", "lah", "kah", "pun", "kan"];
const DEFAULT_STARTERS: [&str; 15] = [
    "saya",
    "aku",
    "selamat",
    "halo",
    "kamu",
    "dia",
    "kami",
    "kita",
    "hai",
    "hei",
    "oh",
    "ya",
    "bang",
    "kak",
    "assalamualaikum",
];
const DEFAULT_CONNECTORS: [&str; 15] = [
    "yang", "dan", "di", "ke", "dari", "untuk", "dengan", "adalah", "ada", "akan", "sudah", "juga",
    "tidak", "ini", "itu",
];

fn adjacent_keys(ch: char) -> &'static str {
    match ch {
        'q' => "wa",
        'w' => "qesa",
        'e' => "wrsd",
        'r' => "etdf",
        't' => "ryfg",
        'y' => "tugh",
        'u' => "yihj",
        'i' => "uojk",
        'o' => "ipkl",
        'p' => "ol",
        'a' => "qwsz",
        's' => "awedxz",
        'd' => "serfcx",
        'f' => "drtgvc",
        'g' => "ftyhbv",
        'h' => "gyujnb",
        'j' => "huikmn",
        'k' => "jiolm",
        'l' => "kop",
        'z' => "asx",
        'x' => "zsdc",
        'c' => "xdfv",
        'v' => "cfgb",
        'b' => "vghn",
        'n' => "bhjm",
        'm' => "njk",
        _ => "",
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WordEntry {
    pub word: String,
    pub freq: i32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Suggestion {
    pub text: String,
    pub is_correction: bool,
    pub is_verbatim: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct PredictionResult {
    pub suggestions: Vec<Suggestion>,
    pub auto_commit_candidate: Option<String>,
}

#[derive(Debug, Default)]
struct TrieNode {
    /// (char, child node index), kept sorted by char for binary search —
    /// same layout as the Kotlin node's parallel sorted arrays.
    children: Vec<(char, usize)>,
    word: Option<String>,
    freq: i32,
    /// Dictionary frequency exactly as loaded, before learned-word
    /// boosting; `clear_user_words` restores `freq` from this snapshot.
    /// `base_freq == 0` marks a learned-only word (removed on wipe).
    base_freq: i32,
    max_subtree_freq: i32,
}

impl TrieNode {
    fn clear(&mut self) {
        self.children.clear();
        self.word = None;
        self.freq = 0;
        self.base_freq = 0;
        self.max_subtree_freq = 0;
    }
}

type FollowerMap = Arc<HashMap<String, i32>>;
type FollowerCacheEntry = (String, String, FollowerMap);

#[derive(Default)]
pub struct IndonesianPredictionEngine {
    nodes: Vec<TrieNode>,
    /// Fuzzy-search index: char length -> (trie node index, freq snapshot
    /// at first insert). The terminal node owns the word's only String.
    words_by_length: HashMap<usize, Vec<(u32, i32)>>,
    bigrams: HashMap<String, Vec<WordEntry>>,
    trigrams: HashMap<(String, String), Vec<WordEntry>>,
    shorthands: HashMap<String, String>,
    user_words: HashMap<String, i32>,
    /// User-taught (previous -> follower) pairs with use counts.
    user_bigrams: HashMap<String, Vec<WordEntry>>,
    /// Most frequent lexicon words, ranked at load; backs next-word
    /// suggestions for contexts that have no bigram followers at all.
    top_words: Vec<String>,
    /// Last computed follower map keyed by (prev, prev2): the previous
    /// words stay constant across all keystrokes of the current word,
    /// so recomputing the merge per keystroke was pure waste.
    /// Invalidated whenever personal pairs change or data reloads.
    follower_cache: RefCell<Option<FollowerCacheEntry>>,
    is_loaded: bool,
}

fn char_len(s: &str) -> usize {
    s.chars().count()
}

fn harden_word(raw: &str) -> String {
    raw.trim().to_lowercase()
}

fn valid_learn_word(clean: &str) -> bool {
    char_len(clean) >= 2 && clean.chars().all(|c| c.is_alphabetic() || c == '-')
}

impl IndonesianPredictionEngine {
    pub fn new() -> IndonesianPredictionEngine {
        IndonesianPredictionEngine {
            nodes: vec![TrieNode::default()],
            ..Default::default()
        }
    }

    pub fn is_loaded(&self) -> bool {
        self.is_loaded
    }

    pub fn load_from_texts(
        &mut self,
        unigrams: &str,
        bigrams: Option<&str>,
        shorthands: Option<&str>,
    ) {
        self.load_from_texts_with_trigrams(unigrams, bigrams, shorthands, None);
    }

    pub fn load_from_texts_with_trigrams(
        &mut self,
        unigrams: &str,
        bigrams: Option<&str>,
        shorthands: Option<&str>,
        trigrams: Option<&str>,
    ) {
        self.clear_base();

        for raw in unigrams.lines() {
            let line = raw.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let Some(tab) = line.find('\t') else {
                continue;
            };
            if tab == 0 {
                continue;
            }
            let word = harden_word(&line[..tab]);
            let Ok(freq) = line[tab + 1..].trim().parse::<i32>() else {
                continue;
            };
            if !word.is_empty() && freq > 0 {
                let idx = self.insert_word(&word, freq, freq >= FUZZY_MIN_FREQ);
                if freq > self.nodes[idx].base_freq {
                    self.nodes[idx].base_freq = freq;
                }
            }
        }

        if let Some(bigram_text) = bigrams {
            let mut grouped: HashMap<String, Vec<WordEntry>> = HashMap::new();
            for raw in bigram_text.lines() {
                let line = raw.trim();
                if line.is_empty() || line.starts_with('#') {
                    continue;
                }
                let parts: Vec<&str> = line.split('\t').collect();
                if parts.len() < 3 {
                    continue;
                }
                let w1 = harden_word(parts[0]);
                let w2 = harden_word(parts[1]);
                let Ok(freq) = parts[2].trim().parse::<i32>() else {
                    continue;
                };
                if !w1.is_empty() && !w2.is_empty() && freq > 0 {
                    grouped
                        .entry(w1)
                        .or_default()
                        .push(WordEntry { word: w2, freq });
                }
            }
            for (key, mut list) in grouped {
                list.sort_by(|a, b| b.freq.cmp(&a.freq));
                list.truncate(MAX_BIGRAM_FOLLOWERS);
                self.bigrams.insert(key, list);
            }
        }

        if let Some(shorthand_text) = shorthands {
            for raw in shorthand_text.lines() {
                let line = raw.trim();
                if line.is_empty() || line.starts_with('#') {
                    continue;
                }
                let Some(tab) = line.find('\t') else {
                    continue;
                };
                if tab == 0 {
                    continue;
                }
                let short_form = harden_word(&line[..tab]);
                let full_form = harden_word(&line[tab + 1..]);
                if !short_form.is_empty() && !full_form.is_empty() {
                    self.shorthands.insert(short_form, full_form);
                }
            }
        }

        if let Some(trigram_text) = trigrams {
            let mut grouped: HashMap<(String, String), Vec<WordEntry>> = HashMap::new();
            for raw in trigram_text.lines() {
                let line = raw.trim();
                if line.is_empty() || line.starts_with('#') {
                    continue;
                }
                let parts: Vec<&str> = line.split('\t').collect();
                if parts.len() < 4 {
                    continue;
                }
                let w1 = harden_word(parts[0]);
                let w2 = harden_word(parts[1]);
                let w3 = harden_word(parts[2]);
                let Ok(freq) = parts[3].trim().parse::<i32>() else {
                    continue;
                };
                if !w1.is_empty() && !w2.is_empty() && !w3.is_empty() && freq > 0 {
                    grouped
                        .entry((w1, w2))
                        .or_default()
                        .push(WordEntry { word: w3, freq });
                }
            }
            for (key, mut list) in grouped {
                list.sort_by(|a, b| b.freq.cmp(&a.freq));
                list.truncate(MAX_TRIGRAM_FOLLOWERS);
                self.trigrams.insert(key, list);
            }
        }

        let mut ranked: Vec<(&String, i32)> = self
            .nodes
            .iter()
            .filter(|n| n.base_freq > 0)
            .filter_map(|n| n.word.as_ref().map(|w| (w, n.base_freq)))
            .collect();
        ranked.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(b.0)));
        self.top_words = ranked
            .iter()
            .take(TOP_WORDS_LIMIT)
            .map(|(w, _)| (*w).clone())
            .collect();

        self.is_loaded = true;
    }

    pub fn set_user_words(&mut self, words: &[(String, i32)]) {
        self.user_words.clear();
        for (raw_word, count) in words {
            let w = raw_word.trim().to_lowercase();
            if char_len(&w) >= 2 && *count > 0 {
                self.user_words.insert(w.clone(), *count);
                let base = self
                    .find_terminal(&w)
                    .map(|idx| self.nodes[idx].freq)
                    .unwrap_or(BASE_USER_FREQ);
                let boosted = base.saturating_add(count.saturating_mul(40));
                self.insert_word(&w, boosted, true);
            }
        }
    }

    pub fn record_user_word(&mut self, word: &str) {
        let clean = word.trim().to_lowercase();
        if char_len(&clean) < 2 || !clean.chars().all(|c| c.is_alphabetic() || c == '-') {
            return;
        }
        let next_count = self
            .user_words
            .get(&clean)
            .copied()
            .unwrap_or(0)
            .saturating_add(1);
        self.user_words.insert(clean.clone(), next_count);
        let base = self
            .find_terminal(&clean)
            .map(|idx| self.nodes[idx].freq)
            .unwrap_or(BASE_USER_FREQ);
        let boosted = base.saturating_add(50);
        self.insert_word(&clean, boosted, true);
    }

    /// Learns a user-specific (previous -> word) pair: the word is also
    /// recorded as a learned unigram, and the pair joins the follower
    /// scores so the user's own phrasing gets predicted next time.
    pub fn record_user_word_pair(&mut self, previous: &str, word: &str) {
        let prev_clean = previous.trim().to_lowercase();
        let clean = word.trim().to_lowercase();
        if !valid_learn_word(&prev_clean) || !valid_learn_word(&clean) {
            return;
        }
        self.record_user_word(&clean);
        let followers = self.user_bigrams.entry(prev_clean).or_default();
        if let Some(entry) = followers.iter_mut().find(|e| e.word == clean) {
            entry.freq = entry.freq.saturating_add(1);
        } else {
            followers.push(WordEntry {
                word: clean,
                freq: 1,
            });
        }
        followers.sort_by(|a, b| b.freq.cmp(&a.freq));
        followers.truncate(MAX_USER_BIGRAM_FOLLOWERS);
        *self.follower_cache.borrow_mut() = None;
        // Amortized prune: only rebuild the keep-set once the cache is
        // meaningfully over capacity, not on every record past it.
        if self.user_bigrams.len() > MAX_USER_BIGRAM_CONTEXTS + 64 {
            let mut contexts: Vec<(String, i32)> = self
                .user_bigrams
                .iter()
                .map(|(k, v)| (k.clone(), v.first().map(|e| e.freq).unwrap_or(0)))
                .collect();
            contexts.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
            let keep: HashSet<String> = contexts
                .iter()
                .take(MAX_USER_BIGRAM_CONTEXTS)
                .map(|(k, _)| k.clone())
                .collect();
            self.user_bigrams.retain(|k, _| keep.contains(k));
        }
    }

    /// Replaces all personal pairs (e.g. loaded from the on-device store).
    pub fn set_user_word_pairs(&mut self, pairs: &[(String, String, i32)]) {
        self.user_bigrams.clear();
        *self.follower_cache.borrow_mut() = None;
        for (raw_prev, raw_word, count) in pairs {
            let prev = raw_prev.trim().to_lowercase();
            let word = raw_word.trim().to_lowercase();
            if valid_learn_word(&prev) && valid_learn_word(&word) && *count > 0 {
                self.user_bigrams
                    .entry(prev)
                    .or_default()
                    .push(WordEntry { word, freq: *count });
            }
        }
        for followers in self.user_bigrams.values_mut() {
            followers.sort_by(|a, b| b.freq.cmp(&a.freq));
            followers.truncate(MAX_USER_BIGRAM_FOLLOWERS);
        }
    }

    /// Drops every learned word AND undoes its effect on the trie:
    /// words that exist in the base dictionary return to their loaded
    /// frequency, learned-only words are removed entirely. (The old
    /// port kept boosted trie frequencies, so "cleared" words kept
    /// surfacing for the rest of the IME session.)
    pub fn clear_user_words(&mut self) {
        let learned: Vec<String> = self.user_words.keys().cloned().collect();
        self.user_words.clear();
        self.user_bigrams.clear();
        *self.follower_cache.borrow_mut() = None;
        for word in &learned {
            self.restore_base_freq(word);
        }
    }

    fn restore_base_freq(&mut self, word: &str) {
        let Some(node_idx) = self.find_terminal(word) else {
            return;
        };
        let base_freq = self.nodes[node_idx].base_freq;
        if base_freq > 0 {
            self.nodes[node_idx].freq = base_freq;
            if let Some(bucket) = self.words_by_length.get_mut(&char_len(word)) {
                for entry in bucket.iter_mut() {
                    if entry.0 as usize == node_idx {
                        entry.1 = base_freq;
                    }
                }
            }
        } else {
            self.nodes[node_idx].word = None;
            self.nodes[node_idx].freq = 0;
            if let Some(bucket) = self.words_by_length.get_mut(&char_len(word)) {
                bucket.retain(|entry| entry.0 as usize != node_idx);
            }
        }
        // Note: ancestor `max_subtree_freq` values may stay stale-high
        // after a downgrade. That only weakens best-first pruning
        // (more nodes visited); returned frequencies stay correct.
    }

    fn find_terminal(&self, word: &str) -> Option<usize> {
        let mut node_idx = 0usize;
        for ch in word.chars() {
            node_idx = self.get_child(node_idx, ch)?;
        }
        if self.nodes[node_idx].word.as_deref() == Some(word) {
            Some(node_idx)
        } else {
            None
        }
    }

    pub fn suggest(
        &self,
        composing: &str,
        previous_word: Option<&str>,
        max_results: usize,
        enable_shorthand: bool,
        enable_autocorrect: bool,
    ) -> PredictionResult {
        self.suggest_inner(
            composing,
            previous_word,
            None,
            max_results,
            enable_shorthand,
            enable_autocorrect,
        )
    }

    /// Like [`Self::suggest`] but with two-word context: `previous_previous_word`
    /// is the word before `previous_word`, letting trigram followers boost
    /// both next-word predictions and prefix completions.
    pub fn suggest_with_context(
        &self,
        composing: &str,
        previous_word: Option<&str>,
        previous_previous_word: Option<&str>,
        max_results: usize,
        enable_shorthand: bool,
        enable_autocorrect: bool,
    ) -> PredictionResult {
        self.suggest_inner(
            composing,
            previous_word,
            previous_previous_word,
            max_results,
            enable_shorthand,
            enable_autocorrect,
        )
    }

    fn suggest_inner(
        &self,
        composing: &str,
        previous_word: Option<&str>,
        previous_previous_word: Option<&str>,
        max_results: usize,
        enable_shorthand: bool,
        enable_autocorrect: bool,
    ) -> PredictionResult {
        if max_results == 0 {
            return PredictionResult {
                suggestions: Vec::new(),
                auto_commit_candidate: None,
            };
        }

        let trimmed = composing.trim();
        if trimmed.is_empty() {
            return self.suggest_next_word(previous_word, previous_previous_word, max_results);
        }

        let lower = trimmed.to_lowercase();
        let mut suggestions: Vec<Suggestion> = Vec::with_capacity(max_results);
        let mut seen: HashSet<String> = HashSet::new();

        // 1. Shorthand expansion check (e.g., yg -> yang, tdk -> tidak)
        let shorthand_target: Option<String> = if enable_shorthand {
            self.shorthands.get(&lower).cloned()
        } else {
            None
        };
        if let Some(target) = &shorthand_target {
            let cased = apply_case(target, trimmed);
            suggestions.push(Suggestion {
                text: cased.clone(),
                is_correction: enable_autocorrect,
                is_verbatim: false,
            });
            seen.insert(cased.to_lowercase());
            if suggestions.len() < max_results && seen.insert(lower.clone()) {
                suggestions.push(Suggestion {
                    text: trimmed.to_string(),
                    is_correction: false,
                    is_verbatim: true,
                });
            }
        }

        // Bigram followers of the previous word boost both prefix
        // completions and fuzzy corrections below.
        let follower_freq = self.follower_freq_for(previous_word, previous_previous_word);

        // 2. Best-First Top-K prefix completions from Trie
        let exact_known =
            self.find_terminal(&lower).is_some() || self.user_words.contains_key(&lower);
        let prefix_candidates = self.collect_prefix_best_first(&lower, 48);
        // Stable sort: exact match first, then effective freq + bigram
        // boost. Scores are precomputed once per candidate — the old
        // comparator re-looked-up user_words on every comparison.
        // Ties keep heap order, matching the old arbitrary-tie behavior.
        let mut decorated: Vec<(bool, i32, WordEntry)> = prefix_candidates
            .into_iter()
            .map(|entry| {
                let exact = entry.word == lower;
                let score = self.effective_freq(&entry.word, entry.freq).saturating_add(
                    follower_freq
                        .get(&entry.word)
                        .copied()
                        .unwrap_or(0)
                        .saturating_mul(BIGRAM_BOOST_MULTIPLIER),
                );
                (exact, score, entry)
            })
            .collect();
        decorated.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| b.1.cmp(&a.1)));
        let prefix_candidates: Vec<WordEntry> = decorated.into_iter().map(|(_, _, e)| e).collect();

        for entry in &prefix_candidates {
            if suggestions.len() >= max_results {
                break;
            }
            let cased = apply_case(&entry.word, trimmed);
            if seen.insert(cased.to_lowercase()) {
                suggestions.push(Suggestion {
                    text: cased,
                    is_correction: false,
                    is_verbatim: false,
                });
            }
        }

        // 3. Dynamic Indonesian clitic / suffix completion (e.g., laptopn -> laptopnya)
        let mut has_clitic_candidate = false;
        if suggestions.len() < max_results && char_len(&lower) >= 4 {
            let clitics = self.collect_clitic_matches(&lower, max_results - suggestions.len());
            for c in clitics {
                if suggestions.len() >= max_results {
                    break;
                }
                let cased = apply_case(&c, trimmed);
                if seen.insert(cased.to_lowercase()) {
                    suggestions.push(Suggestion {
                        text: cased,
                        is_correction: false,
                        is_verbatim: false,
                    });
                    has_clitic_candidate = true;
                }
            }
        }

        // 4. Fuzzy typo correction if no exact word match
        let mut fuzzy_best: Option<String> = None;
        if !exact_known
            && !has_clitic_candidate
            && shorthand_target.is_none()
            && char_len(&lower) >= 2
        {
            let fuzzy_matches = self.find_fuzzy_matches(&lower, max_results, &follower_freq);
            if let Some((top_word, top_dist)) = fuzzy_matches.first() {
                let top_fuzzy = apply_case(top_word, trimmed);
                if enable_autocorrect
                    && prefix_candidates.is_empty()
                    && *top_dist <= AUTO_COMMIT_MAX_DIST
                {
                    fuzzy_best = Some(top_fuzzy.clone());
                }
                if prefix_candidates.is_empty() {
                    for (word, _) in &fuzzy_matches {
                        if suggestions.len() >= max_results {
                            break;
                        }
                        let cased = apply_case(word, trimmed);
                        if seen.insert(cased.to_lowercase()) {
                            suggestions.push(Suggestion {
                                text: cased,
                                is_correction: true,
                                is_verbatim: false,
                            });
                        }
                    }
                } else if suggestions.len() < max_results && seen.insert(top_fuzzy.to_lowercase()) {
                    suggestions.push(Suggestion {
                        text: top_fuzzy,
                        is_correction: true,
                        is_verbatim: false,
                    });
                }
            }
        }

        let auto_commit = if !enable_autocorrect {
            None
        } else if let Some(target) = &shorthand_target {
            Some(apply_case(target, trimmed))
        } else {
            fuzzy_best
        };

        // Keep the verbatim typed word reachable as a chip whenever it is
        // not a known word and autocorrect is about to replace it (or is
        // disabled entirely, e.g. search fields), and whenever no candidate
        // matched at all (unknown names/brands/queries).
        let keep_verbatim = !exact_known
            && char_len(trimmed) >= 2
            && !suggestions
                .iter()
                .any(|s| s.text.eq_ignore_ascii_case(trimmed))
            && (auto_commit.is_some()
                || (!enable_autocorrect && prefix_candidates.is_empty())
                || suggestions.is_empty());
        if keep_verbatim {
            if suggestions.len() < max_results {
                suggestions.push(Suggestion {
                    text: trimmed.to_string(),
                    is_correction: false,
                    is_verbatim: true,
                });
            } else if suggestions.len() >= 2 {
                let last = suggestions.len() - 1;
                suggestions[last] = Suggestion {
                    text: trimmed.to_string(),
                    is_correction: false,
                    is_verbatim: true,
                };
            }
        }

        suggestions.truncate(max_results);
        PredictionResult {
            suggestions,
            auto_commit_candidate: auto_commit,
        }
    }

    fn suggest_next_word(
        &self,
        previous_word: Option<&str>,
        previous_previous_word: Option<&str>,
        max_results: usize,
    ) -> PredictionResult {
        let has_prev = previous_word.map(|w| !w.trim().is_empty()).unwrap_or(false);
        let mut result: Vec<Suggestion> = Vec::with_capacity(max_results);
        let mut seen: HashSet<String> = HashSet::new();

        let follower_map = self.follower_freq_for(previous_word, previous_previous_word);
        let mut followers: Vec<(&String, i32)> =
            follower_map.iter().map(|(w, f)| (w, *f)).collect();
        followers.sort_by(|a, b| b.1.cmp(&a.1));
        for (word, _) in followers {
            if result.len() >= max_results {
                break;
            }
            if seen.insert(word.clone()) {
                result.push(Suggestion {
                    text: word.clone(),
                    is_correction: false,
                    is_verbatim: false,
                });
            }
        }

        // Unigram-prior backoff tier: a context with no bigram, trigram,
        // or personal followers still gets frequency-ranked candidates
        // (every lexicon word is a usable context) instead of dropping
        // straight to the generic connector list.
        if has_prev {
            let prev_lower = previous_word
                .map(|w| w.trim().to_lowercase())
                .unwrap_or_default();
            for word in &self.top_words {
                if result.len() >= max_results {
                    break;
                }
                if *word == prev_lower {
                    continue;
                }
                if seen.insert(word.clone()) {
                    result.push(Suggestion {
                        text: word.clone(),
                        is_correction: false,
                        is_verbatim: false,
                    });
                }
            }
        }

        let fallbacks: &[&str] = if has_prev {
            &DEFAULT_CONNECTORS
        } else {
            &DEFAULT_STARTERS
        };
        for word in fallbacks {
            if result.len() >= max_results {
                break;
            }
            if seen.insert((*word).to_string()) {
                result.push(Suggestion {
                    text: (*word).to_string(),
                    is_correction: false,
                    is_verbatim: false,
                });
            }
        }

        PredictionResult {
            suggestions: result,
            auto_commit_candidate: None,
        }
    }

    /// Cached follower map for a (previous, previous_previous) context.
    /// The context is constant across keystrokes of one word, so the
    /// merge only reruns when the context changes or personal pairs do.
    fn follower_freq_for(
        &self,
        previous_word: Option<&str>,
        previous_previous_word: Option<&str>,
    ) -> FollowerMap {
        let key_prev = previous_word
            .map(|w| w.trim().to_lowercase())
            .unwrap_or_default();
        let key_prev2 = previous_previous_word
            .map(|w| w.trim().to_lowercase())
            .unwrap_or_default();
        {
            let cache = self.follower_cache.borrow();
            if let Some((k1, k2, cached)) = cache.as_ref() {
                if *k1 == key_prev && *k2 == key_prev2 {
                    return Arc::clone(cached);
                }
            }
        }
        let computed = Arc::new(self.compute_follower_freq(previous_word, previous_previous_word));
        *self.follower_cache.borrow_mut() = Some((key_prev, key_prev2, Arc::clone(&computed)));
        computed
    }

    /// Bigram followers for `previous_word`, merging every normalized form
    /// of it: the word itself, its shorthand expansion, and its
    /// clitic-stem when that stem has bigrams. Frequencies merge by max.
    fn compute_follower_freq(
        &self,
        previous_word: Option<&str>,
        previous_previous_word: Option<&str>,
    ) -> HashMap<String, i32> {
        let Some(raw_prev) = previous_word else {
            return HashMap::new();
        };
        let prev = raw_prev.trim().to_lowercase();
        if prev.is_empty() {
            return HashMap::new();
        }

        let mut forms: Vec<String> = vec![prev.clone()];
        if let Some(expanded) = self.shorthands.get(&prev) {
            if expanded != &prev {
                forms.push(expanded.clone());
            }
        }
        let prev_chars: Vec<char> = prev.chars().collect();
        for suffix in INDONESIAN_CLITICS {
            let suffix_len = suffix.chars().count();
            if prev_chars.len() > suffix_len + 2 && prev.ends_with(suffix) {
                let stem: String = prev_chars[..prev_chars.len() - suffix_len].iter().collect();
                if self.bigrams.contains_key(&stem) {
                    forms.push(stem);
                    break;
                }
            }
        }

        let mut out: HashMap<String, i32> = HashMap::new();
        for form in &forms {
            if let Some(entries) = self.bigrams.get(form) {
                for entry in entries {
                    let existing = out.get(&entry.word).copied();
                    if existing.is_none() || entry.freq > existing.unwrap() {
                        out.insert(entry.word.clone(), entry.freq);
                    }
                }
            }
        }

        // Personal pairs: phrasing the user actually types outranks base
        // bigrams after a few uses, below trigram evidence.
        for form in &forms {
            if let Some(entries) = self.user_bigrams.get(form) {
                for entry in entries {
                    let boosted = entry.freq.saturating_mul(PERSONAL_BIGRAM_BOOST);
                    let existing = out.get(&entry.word).copied();
                    if existing.is_none() || boosted > existing.unwrap() {
                        out.insert(entry.word.clone(), boosted);
                    }
                }
            }
        }

        // Trigram context: followers of (previous_previous, previous) pairs
        // across every normalized form combination, boosted so an exact
        // two-word context outranks single-word bigram followers.
        if let Some(raw_prev2) = previous_previous_word {
            let prev2 = raw_prev2.trim().to_lowercase();
            if !prev2.is_empty() {
                let mut forms2: Vec<String> = vec![prev2.clone()];
                if let Some(expanded2) = self.shorthands.get(&prev2) {
                    if expanded2 != &prev2 {
                        forms2.push(expanded2.clone());
                    }
                }
                for f2 in &forms2 {
                    for f1 in &forms {
                        if let Some(entries) = self.trigrams.get(&(f2.clone(), f1.clone())) {
                            for entry in entries {
                                let boosted = entry.freq.saturating_mul(TRIGRAM_BOOST);
                                let existing = out.get(&entry.word).copied();
                                if existing.is_none() || boosted > existing.unwrap() {
                                    out.insert(entry.word.clone(), boosted);
                                }
                            }
                        }
                    }
                }
            }
        }
        out
    }

    fn clear_base(&mut self) {
        for node in self.nodes.iter_mut() {
            node.clear();
        }
        self.words_by_length.clear();
        self.bigrams.clear();
        self.trigrams.clear();
        self.shorthands.clear();
        self.user_bigrams.clear();
        self.top_words.clear();
        *self.follower_cache.borrow_mut() = None;
    }

    fn insert_word(&mut self, word: &str, freq: i32, index_for_fuzzy: bool) -> usize {
        let existing = self.find_terminal(word);
        if let Some(idx) = existing {
            if self.nodes[idx].freq >= freq {
                return idx;
            }
        }
        let is_new = existing.is_none();

        if freq > self.nodes[0].max_subtree_freq {
            self.nodes[0].max_subtree_freq = freq;
        }
        let mut node_idx = 0usize;
        for ch in word.chars() {
            node_idx = self.get_or_insert_child(node_idx, ch);
            if freq > self.nodes[node_idx].max_subtree_freq {
                self.nodes[node_idx].max_subtree_freq = freq;
            }
        }
        let node = &mut self.nodes[node_idx];
        if is_new {
            node.word = Some(word.to_string());
            // base_freq intentionally left 0 here: only the unigram load
            // path sets it (via the returned index), marking dictionary
            // words. Learned-only inserts keep base_freq == 0 so wipe
            // removes their terminal instead of "restoring" them.
        }
        node.freq = freq;

        if is_new && index_for_fuzzy {
            self.words_by_length
                .entry(char_len(word))
                .or_default()
                .push((node_idx as u32, freq));
        }
        node_idx
    }

    fn get_or_insert_child(&mut self, node_idx: usize, ch: char) -> usize {
        let children = &self.nodes[node_idx].children;
        let pos = match children.binary_search_by(|(c, _)| c.cmp(&ch)) {
            Ok(found) => return children[found].1,
            Err(insert_pos) => insert_pos,
        };
        let new_idx = self.nodes.len();
        self.nodes.push(TrieNode::default());
        self.nodes[node_idx].children.insert(pos, (ch, new_idx));
        new_idx
    }

    fn get_child(&self, node_idx: usize, ch: char) -> Option<usize> {
        self.nodes[node_idx]
            .children
            .binary_search_by(|(c, _)| c.cmp(&ch))
            .ok()
            .map(|found| self.nodes[node_idx].children[found].1)
    }

    fn effective_freq(&self, word: &str, base_freq: i32) -> i32 {
        let boost = self
            .user_words
            .get(word)
            .copied()
            .unwrap_or(0)
            .saturating_mul(180);
        base_freq.saturating_add(boost)
    }

    fn collect_prefix_best_first(&self, prefix: &str, limit: usize) -> Vec<WordEntry> {
        let mut node_idx = 0usize;
        for ch in prefix.chars() {
            match self.get_child(node_idx, ch) {
                Some(next) => node_idx = next,
                None => return Vec::new(),
            }
        }

        #[derive(Eq, PartialEq)]
        struct QueueItem {
            max_subtree_freq: i32,
            node: usize,
        }
        impl Ord for QueueItem {
            fn cmp(&self, other: &Self) -> Ordering {
                self.max_subtree_freq.cmp(&other.max_subtree_freq)
            }
        }
        impl PartialOrd for QueueItem {
            fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
                Some(self.cmp(other))
            }
        }

        let mut out: Vec<WordEntry> = Vec::with_capacity(limit);
        let mut pq: BinaryHeap<QueueItem> = BinaryHeap::new();
        pq.push(QueueItem {
            max_subtree_freq: self.nodes[node_idx].max_subtree_freq,
            node: node_idx,
        });

        let mut visits = 0usize;
        while let Some(cur) = pq.pop() {
            visits += 1;
            if visits > MAX_BEST_FIRST_VISITS {
                break;
            }
            if out.len() >= limit && cur.max_subtree_freq <= out.last().unwrap().freq {
                break;
            }
            let node = &self.nodes[cur.node];
            if let Some(w) = &node.word {
                let entry = WordEntry {
                    word: w.clone(),
                    freq: self.effective_freq(w, node.freq),
                };
                // Keep `out` sorted descending by insertion instead of
                // re-sorting the whole vec after every emission.
                let pos = out.partition_point(|e| e.freq > entry.freq);
                out.insert(pos, entry);
                if out.len() > limit {
                    out.pop();
                }
            }
            for &(_, child_idx) in &self.nodes[cur.node].children {
                let child_max = self.nodes[child_idx].max_subtree_freq;
                if out.len() < limit || child_max > out.last().unwrap().freq {
                    pq.push(QueueItem {
                        max_subtree_freq: child_max,
                        node: child_idx,
                    });
                }
            }
        }
        out
    }

    fn collect_clitic_matches(&self, lower: &str, limit: usize) -> Vec<String> {
        if limit == 0 {
            return Vec::new();
        }
        // Byte offsets per char: stem/tail are &str slices of the input,
        // so map lookups need no per-split String allocations.
        let char_indices: Vec<(usize, char)> = lower.char_indices().collect();
        let len = char_indices.len();
        let mut out: Vec<String> = Vec::with_capacity(limit);
        let max_suffix_len = 3usize;
        let min_stem_len = 3usize;
        let start_split = min_stem_len.max(len.saturating_sub(max_suffix_len));
        if len == 0 {
            return out;
        }
        let mut split = len - 1;
        loop {
            if split < start_split {
                break;
            }
            let stem_end = char_indices[split].0;
            let stem = &lower[..stem_end];
            if self.find_terminal(stem).is_some() || self.user_words.contains_key(stem) {
                let tail = &lower[stem_end..];
                for clitic in INDONESIAN_CLITICS {
                    if clitic.starts_with(tail) {
                        out.push(format!("{stem}{clitic}"));
                        if out.len() >= limit {
                            return out;
                        }
                    }
                }
            }
            if split == start_split || split == 0 {
                break;
            }
            split -= 1;
        }
        out
    }

    fn find_fuzzy_matches(
        &self,
        query: &str,
        limit: usize,
        follower_freq: &HashMap<String, i32>,
    ) -> Vec<(String, f64)> {
        let query_chars: Vec<char> = query.chars().collect();
        let len = query_chars.len();
        // Longer words tolerate two weighted edits as *suggestions*; the
        // stricter AUTO_COMMIT_MAX_DIST still guards what Space commits.
        let max_weighted_dist = if len <= 3 {
            1.05
        } else if len <= 5 {
            1.65
        } else {
            2.2
        };
        let mut scored: Vec<(String, f64, f64)> = Vec::new();

        let min_target_len = if len >= 6 {
            (len - 2).max(2)
        } else {
            (len - 1).max(2)
        };
        let max_target_len = if len >= 6 { len + 2 } else { len + 1 };
        // Reused across candidates: collecting a fresh Vec<char> per
        // bucket entry was thousands of allocations per fuzzy lookup.
        let mut word_buf: Vec<char> = Vec::with_capacity(24);
        for target_len in min_target_len..=max_target_len {
            let Some(bucket) = self.words_by_length.get(&target_len) else {
                continue;
            };
            for &(node_idx, snap_freq) in bucket {
                let Some(word) = self.nodes[node_idx as usize].word.as_deref() else {
                    continue;
                };
                word_buf.clear();
                word_buf.extend(word.chars());
                if (word_buf.len() as i32 - len as i32).abs() > 2 {
                    continue;
                }
                if len >= 3
                    && word_buf.len() >= 2
                    && word_buf[0] != query_chars[0]
                    && word_buf[1] != query_chars[1]
                    && word_buf[0] != query_chars[1]
                {
                    continue;
                }
                let dist = weighted_damerau_levenshtein(&query_chars, &word_buf, max_weighted_dist);
                if dist <= max_weighted_dist {
                    let boosted_freq = self.effective_freq(word, snap_freq).saturating_add(
                        follower_freq
                            .get(word)
                            .copied()
                            .unwrap_or(0)
                            .saturating_mul(BIGRAM_BOOST_MULTIPLIER),
                    );
                    let rank_score = boosted_freq as f64 / (1.0 + dist * 4.5);
                    scored.push((word.to_string(), dist, rank_score));
                }
            }
        }

        scored.sort_by(|a, b| b.2.partial_cmp(&a.2).unwrap_or(Ordering::Equal));
        scored.truncate(limit);
        scored.into_iter().map(|(w, d, _)| (w, d)).collect()
    }
}

pub fn weighted_damerau_levenshtein(a: &[char], b: &[char], limit: f64) -> f64 {
    let n = a.len();
    let m = b.len();
    // Rolling rows: this is optimal-string-alignment distance, whose
    // recurrence only reaches two rows back (transposition reads
    // dp[i-2][j-2]). Same values and same early exit as the previous
    // full-matrix version, with three flat buffers rotated in place
    // instead of n+1 row allocations per call.
    let mut prev2: Vec<f64> = vec![0.0; m + 1];
    let mut prev: Vec<f64> = (0..=m).map(|j| j as f64).collect();
    let mut curr: Vec<f64> = vec![0.0; m + 1];

    for i in 1..=n {
        curr[0] = i as f64;
        let mut row_min = f64::MAX;
        for j in 1..=m {
            let sub_cost = if a[i - 1] == b[j - 1] {
                0.0
            } else if adjacent_keys(a[i - 1]).contains(b[j - 1]) {
                0.45
            } else {
                1.0
            };
            let mut best = (prev[j] + 1.0)
                .min(curr[j - 1] + 1.0)
                .min(prev[j - 1] + sub_cost);
            if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] {
                best = best.min(prev2[j - 2] + 0.55);
            }
            curr[j] = best;
            if best < row_min {
                row_min = best;
            }
        }
        if row_min > limit + 1.0 {
            return limit + 1.0;
        }
        std::mem::swap(&mut prev2, &mut prev);
        std::mem::swap(&mut prev, &mut curr);
    }
    prev[m]
}

pub fn apply_case(candidate: &str, typed: &str) -> String {
    if typed.is_empty() {
        return candidate.to_string();
    }
    let letters: Vec<char> = typed.chars().filter(|c| c.is_alphabetic()).collect();
    if letters.is_empty() {
        return candidate.to_string();
    }
    if letters.len() > 1 && letters.iter().all(|c| c.is_uppercase()) {
        return candidate.to_uppercase();
    }
    if typed
        .chars()
        .next()
        .map(|c| c.is_uppercase())
        .unwrap_or(false)
    {
        let mut out = String::with_capacity(candidate.len());
        let mut first = true;
        for ch in candidate.chars() {
            if first {
                out.extend(ch.to_uppercase());
                first = false;
            } else {
                out.push(ch);
            }
        }
        return out;
    }
    candidate.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn engine() -> IndonesianPredictionEngine {
        let mut engine = IndonesianPredictionEngine::new();
        engine.load_from_texts(
            "yang\t9800\nselamat\t5000\npagi\t4800\nmalam\t4500\ntidak\t8700\nterima\t4900\nkasih\t4880\nsaya\t8600\nselalu\t4200\nselesai\t2700\ngue\t8400\ngw\t8300\ngak\t8600\nmager\t6900\ngabut\t6850\ngpp\t7650\nudah\t8350\nlaptop\t4200\n",
            Some("selamat\tpagi\t950\nselamat\tmalam\t920\nterima\tkasih\t990\ngue\tlagi\t960\ngue\tmau\t940\nlagi\tgabut\t930\nlagi\tmager\t910\n"),
            Some("yg\tyang\ntdk\ttidak\n"),
        );
        engine
    }

    fn texts(result: &PredictionResult) -> Vec<String> {
        result.suggestions.iter().map(|s| s.text.clone()).collect()
    }

    #[test]
    fn prefix_completion_orders_by_frequency_and_preserves_case() {
        let res = engine().suggest("Sel", None, 3, true, true);
        assert_eq!(res.suggestions.len(), 3);
        assert_eq!(res.suggestions[0].text, "Selamat");
        assert_eq!(res.suggestions[1].text, "Selalu");
        assert_eq!(res.suggestions[2].text, "Selesai");
        assert_eq!(res.auto_commit_candidate, None);
    }

    #[test]
    fn next_word_bigram_predicts_indonesian_follow_up() {
        let res = engine().suggest("", Some("selamat"), 3, true, true);
        assert!(!res.suggestions.is_empty());
        assert_eq!(res.suggestions[0].text, "pagi");
        assert_eq!(res.suggestions[1].text, "malam");
    }

    #[test]
    fn shorthand_expansion_suggests_full_word_and_keeps_verbatim() {
        let res = engine().suggest("yg", None, 3, true, true);
        assert_eq!(res.suggestions[0].text, "yang");
        assert_eq!(res.suggestions[1].text, "yg");
        assert_eq!(res.auto_commit_candidate.as_deref(), Some("yang"));
    }

    #[test]
    fn fuzzy_typo_correction_fixes_adjacent_and_transposed_typos() {
        let res = engine().suggest("selmat", None, 3, true, true);
        assert_eq!(res.auto_commit_candidate.as_deref(), Some("selamat"));
        assert_eq!(res.suggestions[0].text, "selamat");
    }

    #[test]
    fn all_caps_input_preserves_upper_case() {
        let res = engine().suggest("TER", None, 3, true, true);
        assert_eq!(res.suggestions[0].text, "TERIMA");
    }

    #[test]
    fn informal_and_gaul_words_are_not_overwritten_and_predict_next_word() {
        let e = engine();
        let gaul_word = e.suggest("gw", None, 3, true, true);
        assert_eq!(gaul_word.auto_commit_candidate, None);
        assert_eq!(gaul_word.suggestions[0].text, "gw");

        let gaul_prefix = e.suggest("mag", None, 3, true, true);
        assert_eq!(gaul_prefix.suggestions[0].text, "mager");

        let gaul_next = e.suggest("", Some("gue"), 3, true, true);
        assert_eq!(gaul_next.suggestions[0].text, "lagi");
        assert_eq!(gaul_next.suggestions[1].text, "mau");
    }

    #[test]
    fn dynamic_clitic_completion_suggests_nya_and_ku() {
        let res = engine().suggest("laptopn", None, 3, true, true);
        assert!(texts(&res).iter().any(|t| t == "laptopnya"));
    }

    #[test]
    fn bigram_context_boosts_prefix_completion() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts(
            "kamu\t9000\nkalau\t8000\nkata\t7000\nkasih\t4000\nterima\t9000\n",
            Some("terima\tkasih\t900\n"),
            Some(""),
        );
        assert_eq!(
            mini.suggest("ka", None, 3, true, true).suggestions[0].text,
            "kamu"
        );
        let with_context = mini.suggest("ka", Some("terima"), 3, true, true);
        assert_eq!(with_context.suggestions[0].text, "kasih");
    }

    #[test]
    fn next_word_normalizes_shorthand_and_clitic_previous_word() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts(
            "yang\t9000\nsekarang\t8000\nsekali\t7000\nrumah\t8000\nbesar\t9000\nbaru\t8500\n",
            Some("yang\tsekarang\t900\nyang\tsekali\t800\nrumah\tbesar\t900\nrumah\tbaru\t800\n"),
            Some("yg\tyang\n"),
        );
        let after_shorthand = mini.suggest("", Some("yg"), 3, true, true);
        assert_eq!(after_shorthand.suggestions[0].text, "sekarang");
        assert_eq!(after_shorthand.suggestions[1].text, "sekali");
        let after_clitic = mini.suggest("", Some("rumahnya"), 3, true, true);
        assert_eq!(after_clitic.suggestions[0].text, "besar");
    }

    #[test]
    fn fuzzy_long_word_two_edits_suggests_but_does_not_auto_commit() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts(
            "pembangunan\t9000\nrumah\t8000\nsekali\t7000\n",
            Some(""),
            Some(""),
        );
        let res = mini.suggest("pembngunn", None, 3, true, true);
        assert!(texts(&res).iter().any(|t| t == "pembangunan"));
        assert_eq!(res.auto_commit_candidate, None);
    }

    #[test]
    fn unknown_word_verbatim_chip_keeps_typed_text() {
        let e = engine();
        let search_res = e.suggest("sneakers", None, 3, true, false);
        assert_eq!(search_res.auto_commit_candidate, None);
        assert!(search_res
            .suggestions
            .iter()
            .any(|s| s.text == "sneakers" && s.is_verbatim));

        let gibberish = e.suggest("zxqw", None, 3, true, true);
        assert_eq!(gibberish.auto_commit_candidate, None);
        assert!(gibberish
            .suggestions
            .iter()
            .any(|s| s.text == "zxqw" && s.is_verbatim));
    }

    #[test]
    fn bundled_full_indonesian_corpus_loads_and_predicts() {
        let base = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../app/src/main/assets/dict"
        );
        let unigrams = std::fs::read_to_string(format!("{base}/id_unigrams.tsv")).unwrap();
        let bigrams = std::fs::read_to_string(format!("{base}/id_bigrams.tsv")).unwrap();
        let shorthands = std::fs::read_to_string(format!("{base}/id_shorthands.tsv")).unwrap();

        let mut full = IndonesianPredictionEngine::new();
        full.load_from_texts(&unigrams, Some(&bigrams), Some(&shorthands));
        assert!(full.is_loaded());

        assert_eq!(
            full.suggest("abdika", None, 3, true, true).suggestions[0].text,
            "abdikasi"
        );
        let single_m = texts(&full.suggest("m", None, 3, true, true));
        assert!(single_m
            .iter()
            .any(|t| t == "mau" || t == "mereka" || t == "masih"));
        assert_eq!(
            full.suggest("santu", None, 3, true, true).suggestions[0].text,
            "santuy"
        );
        assert_eq!(
            full.suggest("alhmdlh", None, 3, true, true)
                .auto_commit_candidate
                .as_deref(),
            Some("alhamdulillah")
        );
        assert_eq!(
            full.suggest("yg", None, 3, true, true)
                .auto_commit_candidate
                .as_deref(),
            Some("yang")
        );
        assert_eq!(
            full.suggest("gk", None, 3, true, true)
                .auto_commit_candidate
                .as_deref(),
            Some("nggak")
        );
        assert_eq!(
            full.suggest("", Some("sudah"), 3, true, true).suggestions[0].text,
            "sampai"
        );
    }

    #[test]
    fn trigram_next_word_beats_plain_bigram() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts_with_trigrams(
            "saya\t9000\nmau\t9000\npergi\t8000\ndatang\t9500\nmakan\t7000\n",
            Some("mau\tdatang\t950\nmau\tmakan\t900\n"),
            Some(""),
            Some("saya\tmau\tpergi\t900\n"),
        );
        // Single-word context: the plain bigram winner leads.
        let plain = mini.suggest("", Some("mau"), 3, true, true);
        assert_eq!(plain.suggestions[0].text, "datang");
        // Two-word context: the trigram follower outranks it.
        let with_ctx = mini.suggest_with_context("", Some("mau"), Some("saya"), 3, true, true);
        assert_eq!(with_ctx.suggestions[0].text, "pergi");
    }

    #[test]
    fn trigram_boosts_prefix_completion() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts_with_trigrams(
            "terima\t9000\nkasih\t9000\nbanyak\t3000\nbagus\t8000\nbaik\t6000\n",
            Some(""),
            Some(""),
            Some("terima\tkasih\tbanyak\t900\n"),
        );
        let plain = mini.suggest("ba", Some("kasih"), 3, true, true);
        assert_eq!(plain.suggestions[0].text, "bagus");
        let with_ctx =
            mini.suggest_with_context("ba", Some("kasih"), Some("terima"), 3, true, true);
        assert_eq!(with_ctx.suggestions[0].text, "banyak");
    }

    #[test]
    fn bundled_corpus_expanded_coverage() {
        let base = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../app/src/main/assets/dict"
        );
        let unigrams = std::fs::read_to_string(format!("{base}/id_unigrams.tsv")).unwrap();
        let bigrams = std::fs::read_to_string(format!("{base}/id_bigrams.tsv")).unwrap();
        let shorthands = std::fs::read_to_string(format!("{base}/id_shorthands.tsv")).unwrap();
        let trigrams = std::fs::read_to_string(format!("{base}/id_trigrams.tsv")).unwrap();

        let mut full = IndonesianPredictionEngine::new();
        full.load_from_texts_with_trigrams(
            &unigrams,
            Some(&bigrams),
            Some(&shorthands),
            Some(&trigrams),
        );
        assert!(full.is_loaded());

        // Expanded bigram coverage: besok -> pagi is the top follower now.
        assert_eq!(
            full.suggest("", Some("besok"), 3, true, true).suggestions[0].text,
            "pagi"
        );
        // Trigram context: terima kasih -> banyak.
        assert_eq!(
            full.suggest_with_context("", Some("kasih"), Some("terima"), 3, true, true)
                .suggestions[0]
                .text,
            "banyak"
        );
        // New modern vocabulary is completable.
        assert_eq!(
            full.suggest("smartw", None, 3, true, true).suggestions[0].text,
            "smartwatch"
        );
        // Raised everyday word completing as expected.
        assert_eq!(
            full.suggest("rendan", None, 3, true, true).suggestions[0].text,
            "rendang"
        );
        // New shorthand expansion.
        assert_eq!(
            full.suggest("bsok", None, 3, true, true)
                .auto_commit_candidate
                .as_deref(),
            Some("besok")
        );
    }

    #[test]
    fn clear_user_words_restores_base_freq_and_removes_learned_only() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts(
            "apel\t1000\naplikasi\t900\npisang\t800\n",
            Some(""),
            Some(""),
        );
        // Heavy learning boosts aplikasi above apel and adds a
        // learned-only word under the same prefix.
        mini.set_user_words(&[("aplikasi".to_string(), 100), ("apricot".to_string(), 100)]);
        let boosted = mini.suggest("ap", None, 3, true, true);
        assert_eq!(boosted.suggestions[0].text, "aplikasi");
        assert!(texts(&boosted).iter().any(|t| t == "apricot"));

        mini.clear_user_words();

        // Base frequencies restored: apel leads again, and the
        // learned-only word no longer surfaces anywhere.
        let cleared = mini.suggest("ap", None, 3, true, true);
        assert_eq!(cleared.suggestions[0].text, "apel");
        assert!(!texts(&cleared).iter().any(|t| t == "apricot"));
        let apr = mini.suggest("apr", None, 3, true, true);
        assert!(!texts(&apr).iter().any(|t| t == "apricot"));
    }

    #[test]
    fn clear_user_words_is_idempotent_and_relearning_works_after() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts("apel\t1000\naplikasi\t900\n", Some(""), Some(""));
        mini.clear_user_words();
        mini.record_user_word("aplikasi");
        let res = mini.suggest("apl", None, 3, true, true);
        assert_eq!(res.suggestions[0].text, "aplikasi");
        mini.clear_user_words();
        mini.clear_user_words();
        let after = mini.suggest("ap", None, 3, true, true);
        assert_eq!(after.suggestions[0].text, "apel");
    }

    #[test]
    fn personal_pair_learning_predicts_user_phrasing_and_wipe_removes_it() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts(
            "saya\t9000\nmau\t9000\ndatang\t9500\npergi\t8000\npesta\t9500\n",
            Some("mau\tdatang\t950\n"),
            Some(""),
        );
        // Base bigram wins before any personal learning.
        assert_eq!(
            mini.suggest("", Some("mau"), 3, true, true).suggestions[0].text,
            "datang"
        );
        // Without personal evidence the higher-frequency "pesta" wins
        // the "pe" completion in this context.
        assert_eq!(
            mini.suggest("pe", Some("mau"), 3, true, true).suggestions[0].text,
            "pesta"
        );
        // Two personal uses (2 * 600 = 1200 > 950) flip the top-1.
        mini.record_user_word_pair("mau", "pergi");
        mini.record_user_word_pair("mau", "pergi");
        assert_eq!(
            mini.suggest("", Some("mau"), 3, true, true).suggestions[0].text,
            "pergi"
        );
        // Personal pairs also boost prefix completion in that context.
        let comp = mini.suggest("pe", Some("mau"), 3, true, true);
        assert_eq!(comp.suggestions[0].text, "pergi");
        // Loaded-from-store pairs behave the same.
        mini.set_user_word_pairs(&[("mau".to_string(), "datang".to_string(), 5)]);
        assert_eq!(
            mini.suggest("", Some("mau"), 3, true, true).suggestions[0].text,
            "datang"
        );
        // Wipe removes personal knowledge entirely.
        mini.clear_user_words();
        assert_eq!(
            mini.suggest("", Some("mau"), 3, true, true).suggestions[0].text,
            "datang"
        );
        let comp = mini.suggest("pe", Some("mau"), 3, true, true);
        assert_eq!(comp.suggestions[0].text, "pesta");
    }

    #[test]
    fn unigram_backoff_tier_covers_unknown_context() {
        let mut mini = IndonesianPredictionEngine::new();
        mini.load_from_texts("kuda\t9999\nsapi\t9000\nzebra\t8000\n", Some(""), Some(""));
        // "zebra" is in the lexicon but has no bigram followers: the
        // unigram-prior tier supplies frequency-ranked candidates.
        let res = mini.suggest("", Some("zebra"), 3, true, true);
        assert_eq!(res.suggestions[0].text, "kuda");
        assert!(!res.suggestions.is_empty());
        // The context word itself is never echoed back.
        assert!(!texts(&res).iter().any(|t| t == "zebra"));
    }

    #[test]
    fn modern_and_cultural_vocabulary_and_slang_guard() {
        let base = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../app/src/main/assets/dict"
        );
        let unigrams = std::fs::read_to_string(format!("{base}/id_unigrams.tsv")).unwrap();
        let bigrams = std::fs::read_to_string(format!("{base}/id_bigrams.tsv")).unwrap();
        let shorthands = std::fs::read_to_string(format!("{base}/id_shorthands.tsv")).unwrap();
        let trigrams = std::fs::read_to_string(format!("{base}/id_trigrams.tsv")).unwrap();

        let mut full = IndonesianPredictionEngine::new();
        full.load_from_texts_with_trigrams(
            &unigrams,
            Some(&bigrams),
            Some(&shorthands),
            Some(&trigrams),
        );

        assert_eq!(
            full.suggest("shope", None, 3, true, true).suggestions[0].text,
            "shopee"
        );
        assert_eq!(
            full.suggest("tikto", None, 3, true, true).suggestions[0].text,
            "tiktok"
        );
        assert_eq!(
            full.suggest("gofoo", None, 3, true, true).suggestions[0].text,
            "gofood"
        );
        assert_eq!(
            full.suggest("ngodi", None, 3, true, true).suggestions[0].text,
            "ngoding"
        );
        // Everyday cultural/religious words promoted into fuzzy index.
        assert_eq!(
            full.suggest("lebarna", None, 3, true, true)
                .auto_commit_candidate
                .as_deref(),
            Some("lebaran")
        );
        assert_eq!(
            full.suggest("puskesms", None, 3, true, true)
                .auto_commit_candidate
                .as_deref(),
            Some("puskesmas")
        );
        // Intentional slang should not be force-replaced on Space.
        assert_eq!(
            full.suggest("otw", None, 3, true, true)
                .auto_commit_candidate,
            None
        );
    }
}
