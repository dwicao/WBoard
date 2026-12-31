//! Held-out accuracy/coverage harness for the Indonesian prediction
//! engine. Metrics are printed (one `EVAL_METRIC` line each) on every run
//! and the accuracy/coverage rates are asserted against ratchet
//! thresholds, so a regression fails CI instead of shipping silently.
//!
//! The sentences in `eval_sentences.txt` are frozen and must never be
//! used as dictionary-generation sources.

use std::time::{Duration, Instant};
use wboard_core::prediction::IndonesianPredictionEngine;

// Ratchet thresholds, measured on the frozen eval set (see git history
// for the baseline run). Raise-only: never lower to make a run pass.
// Baseline (pre-expansion): nextword top1 0.0283 / top3 0.0897,
// nextword2 top1 0.0262 / top3 0.0890, completion top3 0.4688.
// v1.3.x (template corpus): top1 0.0349 / 0.0356, top3 0.0897 / 0.0859,
// completion 0.4733.
// v1.4.0 (real Indonesian corpus, 78k unigrams / 5.5k bigram / 12k trigram):
// nextword top1 0.0652 / top3 0.1265, nextword2 top1 0.0691 / top3 0.1319,
// completion top1 0.1222 / top3 0.5575.
const NEXTWORD_TOP1_MIN: f64 = 0.060;
const NEXTWORD_TOP3_MIN: f64 = 0.120;
const NEXTWORD2_TOP1_MIN: f64 = 0.064;
const NEXTWORD2_TOP3_MIN: f64 = 0.125;
const COMPLETION_TOP3_MIN: f64 = 0.545;

// Timing budgets (debug-profile CI numbers; generous headroom over
// measured values for shared-runner noise — regression tripwires, not
// targets). Measured baseline -> after perf steps: load 294ms -> 169ms,
// suggest mean 376us -> ~260us, fuzzy mean 29.0ms -> ~18-19ms.
const LOAD_MS_MAX: u128 = 600;
const SUGGEST_MEAN_US_MAX: f64 = 800.0;
const SUGGEST_P95_US_MAX: f64 = 800.0;
const FUZZY_MEAN_US_MAX: f64 = 40000.0;
const FUZZY_P95_US_MAX: f64 = 70000.0;

fn bundled_engine() -> (IndonesianPredictionEngine, Duration) {
    let base = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../app/src/main/assets/dict"
    );
    let unigrams = std::fs::read_to_string(format!("{base}/id_unigrams.tsv")).unwrap();
    let bigrams = std::fs::read_to_string(format!("{base}/id_bigrams.tsv")).unwrap();
    let shorthands = std::fs::read_to_string(format!("{base}/id_shorthands.tsv")).unwrap();
    let trigrams = std::fs::read_to_string(format!("{base}/id_trigrams.tsv")).unwrap();
    let mut engine = IndonesianPredictionEngine::new();
    let started = Instant::now();
    engine.load_from_texts_with_trigrams(
        &unigrams,
        Some(&bigrams),
        Some(&shorthands),
        Some(&trigrams),
    );
    (engine, started.elapsed())
}

fn latency_stats(times: &mut [Duration]) -> (f64, f64, f64) {
    if times.is_empty() {
        return (0.0, 0.0, 0.0);
    }
    times.sort();
    let total_us: f64 = times.iter().map(|d| d.as_micros() as f64).sum();
    let mean = total_us / times.len() as f64;
    let p95 = times[(times.len() as f64 * 0.95) as usize].as_micros() as f64;
    let max = times[times.len() - 1].as_micros() as f64;
    (mean, p95, max)
}

fn normalize(token: &str) -> Option<String> {
    let cleaned: String = token
        .trim_matches(|c: char| !c.is_alphabetic() && c != '-')
        .to_lowercase();
    if cleaned.chars().count() >= 2 && cleaned.chars().all(|c| c.is_alphabetic() || c == '-') {
        Some(cleaned)
    } else {
        None
    }
}

fn tokenize(sentence: &str) -> Vec<String> {
    sentence.split_whitespace().filter_map(normalize).collect()
}

fn hits(suggestions_top: &[String], target: &str) -> bool {
    suggestions_top.iter().any(|s| s == target)
}

#[test]
fn prediction_accuracy_and_coverage_on_held_out_set() {
    let (engine, load_time) = bundled_engine();
    assert!(engine.is_loaded());
    let mut suggest_times: Vec<Duration> = Vec::new();

    let eval_text = include_str!("eval_sentences.txt");
    let sentences: Vec<&str> = eval_text
        .lines()
        .map(|l| l.trim())
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
        .collect();
    assert!(
        sentences.len() >= 100,
        "eval set shrank below 100 sentences: {}",
        sentences.len()
    );

    // --- Next-word accuracy (single-word and two-word context) ---
    let (mut n1_total, mut n1_top1, mut n1_top3) = (0usize, 0usize, 0usize);
    let (mut n2_total, mut n2_top1, mut n2_top3) = (0usize, 0usize, 0usize);
    let mut empty_next = 0usize;
    // --- Completion accuracy (prefix = first half, min 2 chars) ---
    let (mut c_total, mut c_top1, mut c_top3) = (0usize, 0usize, 0usize);
    let mut empty_completion = 0usize;

    for sentence in &sentences {
        let tokens = tokenize(sentence);
        for (i, token) in tokens.iter().enumerate() {
            if i >= 1 {
                let prev = &tokens[i - 1];
                let started = Instant::now();
                let res = engine.suggest("", Some(prev), 3, true, true);
                suggest_times.push(started.elapsed());
                let texts: Vec<String> = res
                    .suggestions
                    .iter()
                    .map(|s| s.text.to_lowercase())
                    .collect();
                if texts.is_empty() {
                    empty_next += 1;
                }
                n1_total += 1;
                if texts.first().map(|t| t == token).unwrap_or(false) {
                    n1_top1 += 1;
                }
                if hits(&texts, token) {
                    n1_top3 += 1;
                }
            }
            if i >= 2 {
                let prev2 = &tokens[i - 2];
                let prev = &tokens[i - 1];
                let started = Instant::now();
                let res = engine.suggest_with_context("", Some(prev), Some(prev2), 3, true, true);
                suggest_times.push(started.elapsed());
                let texts: Vec<String> = res
                    .suggestions
                    .iter()
                    .map(|s| s.text.to_lowercase())
                    .collect();
                n2_total += 1;
                if texts.first().map(|t| t == token).unwrap_or(false) {
                    n2_top1 += 1;
                }
                if hits(&texts, token) {
                    n2_top3 += 1;
                }
            }
            if token.chars().count() >= 3 {
                let prefix_len = (token.chars().count() / 2).max(2);
                let prefix: String = token.chars().take(prefix_len).collect();
                let prev = if i >= 1 {
                    Some(tokens[i - 1].as_str())
                } else {
                    None
                };
                let started = Instant::now();
                let res = engine.suggest(&prefix, prev, 3, true, true);
                suggest_times.push(started.elapsed());
                let texts: Vec<String> = res
                    .suggestions
                    .iter()
                    .map(|s| s.text.to_lowercase())
                    .collect();
                if texts.is_empty() {
                    empty_completion += 1;
                }
                c_total += 1;
                if texts.first().map(|t| t == token).unwrap_or(false) {
                    c_top1 += 1;
                }
                if hits(&texts, token) {
                    c_top3 += 1;
                }
            }
        }
    }

    // --- Coverage sweep: every lexicon word as next-word context, and
    // every other lexicon word's half-prefix as composing text. ---
    let base = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../app/src/main/assets/dict"
    );
    let unigrams = std::fs::read_to_string(format!("{base}/id_unigrams.tsv")).unwrap();
    let words: Vec<String> = unigrams
        .lines()
        .filter_map(|l| l.split('\t').next())
        .map(|w| w.trim().to_lowercase())
        .filter(|w| w.chars().count() >= 2)
        .collect();
    let mut sweep_empty_next = 0usize;
    let mut sweep_empty_prefix = 0usize;
    for (idx, w) in words.iter().enumerate() {
        if idx % 7 == 0 {
            let res = engine.suggest("", Some(w), 3, true, true);
            if res.suggestions.is_empty() {
                sweep_empty_next += 1;
            }
        }
        if idx % 11 == 0 && w.chars().count() >= 4 {
            let prefix: String = w.chars().take(w.chars().count() / 2).collect();
            let res = engine.suggest(&prefix, None, 3, true, true);
            if res.suggestions.is_empty() {
                sweep_empty_prefix += 1;
            }
        }
    }
    // --- Typo-heavy latency: adjacent-swap typos of long words drive
    // the fuzzy path (full bucket scans) the hardest. ---
    let long_words: Vec<&String> = words.iter().filter(|w| w.chars().count() >= 7).collect();
    let stride = (long_words.len() / 300).max(1);
    let mut fuzzy_times: Vec<Duration> = Vec::new();
    for (idx, word) in long_words.iter().enumerate() {
        if idx % stride != 0 {
            continue;
        }
        let mut chars: Vec<char> = word.chars().collect();
        chars.swap(2, 3);
        let typo: String = chars.into_iter().collect();
        let started = Instant::now();
        let _ = engine.suggest(&typo, None, 3, true, true);
        fuzzy_times.push(started.elapsed());
    }

    let sweep_next_total = words.len().div_ceil(7);
    let sweep_prefix_total = words
        .iter()
        .enumerate()
        .filter(|(i, w)| i % 11 == 0 && w.chars().count() >= 4)
        .count();

    let rate = |num: usize, den: usize| {
        if den == 0 {
            0.0
        } else {
            num as f64 / den as f64
        }
    };
    let next1_top1 = rate(n1_top1, n1_total);
    let next1_top3 = rate(n1_top3, n1_total);
    let next2_top1 = rate(n2_top1, n2_total);
    let next2_top3 = rate(n2_top3, n2_total);
    let completion_top1 = rate(c_top1, c_total);
    let completion_top3 = rate(c_top3, c_total);

    eprintln!(
        "EVAL_METRIC nextword_top1={:.4} nextword_top3={:.4} (n={})",
        next1_top1, next1_top3, n1_total
    );
    eprintln!(
        "EVAL_METRIC nextword2_top1={:.4} nextword2_top3={:.4} (n={})",
        next2_top1, next2_top3, n2_total
    );
    eprintln!(
        "EVAL_METRIC completion_top1={:.4} completion_top3={:.4} (n={})",
        completion_top1, completion_top3, c_total
    );
    eprintln!(
        "EVAL_METRIC empty_next={} empty_completion={} sweep_empty_next={}/{} sweep_empty_prefix={}/{} lexicon_words={}",
        empty_next,
        empty_completion,
        sweep_empty_next,
        sweep_next_total,
        sweep_empty_prefix,
        sweep_prefix_total,
        words.len()
    );
    let (s_mean, s_p95, s_max) = latency_stats(&mut suggest_times);
    let (f_mean, f_p95, f_max) = latency_stats(&mut fuzzy_times);
    eprintln!(
        "EVAL_METRIC load_ms={} suggest_mean_us={:.1} suggest_p95_us={:.1} suggest_max_us={:.1} fuzzy_mean_us={:.1} fuzzy_p95_us={:.1} fuzzy_max_us={:.1} fuzzy_n={}",
        load_time.as_millis(),
        s_mean,
        s_p95,
        s_max,
        f_mean,
        f_p95,
        f_max,
        fuzzy_times.len()
    );

    // Coverage invariant: the strip must never be empty in these paths.
    assert_eq!(
        empty_next, 0,
        "next-word returned no suggestion on eval set"
    );
    assert_eq!(
        empty_completion, 0,
        "completion returned no suggestion on eval set"
    );
    assert_eq!(
        sweep_empty_next, 0,
        "next-word returned no suggestion for some lexicon context"
    );
    assert_eq!(
        sweep_empty_prefix, 0,
        "completion returned no suggestion for some lexicon prefix"
    );

    // Accuracy ratchets (tightened as the model improves).
    assert!(
        next1_top1 >= NEXTWORD_TOP1_MIN,
        "next-word top1 {next1_top1:.4} below ratchet {NEXTWORD_TOP1_MIN:.4}"
    );
    assert!(
        next1_top3 >= NEXTWORD_TOP3_MIN,
        "next-word top3 {next1_top3:.4} below ratchet {NEXTWORD_TOP3_MIN:.4}"
    );
    assert!(
        next2_top1 >= NEXTWORD2_TOP1_MIN,
        "next-word-tok2 top1 {next2_top1:.4} below ratchet {NEXTWORD2_TOP1_MIN:.4}"
    );
    assert!(
        next2_top3 >= NEXTWORD2_TOP3_MIN,
        "next-word-tok2 top3 {next2_top3:.4} below ratchet {NEXTWORD2_TOP3_MIN:.4}"
    );
    assert!(
        completion_top3 >= COMPLETION_TOP3_MIN,
        "completion top3 {completion_top3:.4} below ratchet {COMPLETION_TOP3_MIN:.4}"
    );

    // Timing budgets (see constants; generous on purpose for CI noise).
    assert!(
        load_time.as_millis() <= LOAD_MS_MAX,
        "corpus load {}ms above budget {LOAD_MS_MAX}ms",
        load_time.as_millis()
    );
    assert!(
        s_mean <= SUGGEST_MEAN_US_MAX,
        "suggest mean {s_mean:.0}us above budget {SUGGEST_MEAN_US_MAX:.0}us"
    );
    assert!(
        s_p95 <= SUGGEST_P95_US_MAX,
        "suggest p95 {s_p95:.0}us above budget {SUGGEST_P95_US_MAX:.0}us"
    );
    assert!(
        f_mean <= FUZZY_MEAN_US_MAX,
        "fuzzy mean {f_mean:.0}us above budget {FUZZY_MEAN_US_MAX:.0}us"
    );
    assert!(
        f_p95 <= FUZZY_P95_US_MAX,
        "fuzzy p95 {f_p95:.0}us above budget {FUZZY_P95_US_MAX:.0}us"
    );
}
