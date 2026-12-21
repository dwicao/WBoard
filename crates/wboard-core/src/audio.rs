//! Pure audio/transcript helpers for Whisper offline dictation, ported 1:1
//! from `WhisperAudioProcessor`:
//! - normalized RMS for the live waveform
//! - energy-based silence trimming (prevents Whisper silence hallucinations)
//! - hallucination / non-speech tag cleanup

pub const SAMPLE_RATE_HZ: i32 = 16000;
const MIN_SPEECH_SAMPLES: usize = (SAMPLE_RATE_HZ / 4) as usize; // 250ms
const PAD_SAMPLES: usize = (SAMPLE_RATE_HZ / 4) as usize; // 250ms padding

pub fn compute_normalized_rms(pcm_chunk: &[i16], count: usize) -> f32 {
    if count == 0 {
        return 0.0;
    }
    let usable = count.min(pcm_chunk.len());
    if usable == 0 {
        return 0.0;
    }
    let mut sum_sq = 0.0f64;
    for sample in &pcm_chunk[..usable] {
        let f = *sample as f64 / 32768.0;
        sum_sq += f * f;
    }
    let rms = (sum_sq / usable as f64).sqrt() as f32;
    // Boost typical speech RMS [0.005 .. 0.25] into [0 .. 1]
    ((rms - 0.004) / 0.18).clamp(0.0, 1.0)
}

pub fn trim_silence(samples: &[f32], threshold: f32) -> Vec<f32> {
    if samples.is_empty() {
        return Vec::new();
    }

    let window = (SAMPLE_RATE_HZ / 50) as usize; // 20ms frames (320 samples)
    let mut first_speech: Option<usize> = None;
    let mut last_speech = 0usize;

    let mut i = 0usize;
    while i < samples.len() {
        let end = (i + window).min(samples.len());
        let mut sum_sq = 0.0f64;
        for sample in &samples[i..end] {
            let s = *sample as f64;
            sum_sq += s * s;
        }
        let rms = (sum_sq / (end - i) as f64).sqrt() as f32;
        if rms >= threshold {
            if first_speech.is_none() {
                first_speech = Some(i);
            }
            last_speech = end;
        }
        i = end;
    }

    let Some(first) = first_speech else {
        return Vec::new();
    };
    if last_speech - first < MIN_SPEECH_SAMPLES {
        return Vec::new();
    }

    let start = first.saturating_sub(PAD_SAMPLES);
    let stop = (last_speech + PAD_SAMPLES).min(samples.len());
    samples[start..stop].to_vec()
}

/// Removes `[...]` spans, `(...)` spans and `*...*` spans (each replaced by
/// one space, matching `\[[^\]]*]`, `\([^)]*\)`, `\*[^*]*\*`), then collapses
/// whitespace runs to single spaces and trims — the Kotlin
/// `sanitizeTranscript` pipeline, implemented as scans.
pub fn sanitize_transcript(raw: &str) -> String {
    fn strip_spans(chars: &[char], open: char, close: char, out: &mut String) {
        let mut i = 0usize;
        while i < chars.len() {
            if chars[i] == open {
                if let Some(rel_end) = chars[i + 1..].iter().position(|c| *c == close) {
                    out.push(' ');
                    i += rel_end + 2;
                    continue;
                }
            }
            out.push(chars[i]);
            i += 1;
        }
    }

    let stage1: Vec<char> = {
        let mut s = String::new();
        strip_spans(&raw.chars().collect::<Vec<_>>(), '[', ']', &mut s);
        s.chars().collect()
    };
    let stage2: Vec<char> = {
        let mut s = String::new();
        strip_spans(&stage1, '(', ')', &mut s);
        s.chars().collect()
    };
    // For `*...*` the delimiters are the same char on both sides.
    let stage3 = {
        let mut s = String::new();
        strip_spans(&stage2, '*', '*', &mut s);
        s
    };

    // \s+ -> " ", then trim.
    let mut out = String::with_capacity(stage3.len());
    let mut in_ws = false;
    for ch in stage3.chars() {
        if ch.is_whitespace() {
            if !in_ws {
                out.push(' ');
                in_ws = true;
            }
        } else {
            in_ws = false;
            out.push(ch);
        }
    }
    out.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trim_silence_returns_empty_for_quiet_audio() {
        let silence = vec![0.001f32; 16000];
        assert!(trim_silence(&silence, 0.012).is_empty());
    }

    #[test]
    fn trim_silence_keeps_speech_with_padding() {
        let mut samples = vec![0.0f32; 32000];
        for slot in &mut samples[12000..20000] {
            *slot = 0.25;
        }
        let trimmed = trim_silence(&samples, 0.012);
        assert!((12000..=17000).contains(&trimmed.len()));
    }

    #[test]
    fn sanitize_transcript_removes_whisper_bracket_artifacts() {
        assert_eq!(
            sanitize_transcript("  [BLANK_AUDIO] Halo apa kabar (musik) *tertawa* semua  "),
            "Halo apa kabar semua"
        );
    }

    #[test]
    fn sanitize_transcript_keeps_unmatched_openers() {
        assert_eq!(
            sanitize_transcript("halo [tidak selesai"),
            "halo [tidak selesai"
        );
    }

    #[test]
    fn rms_is_zero_for_empty_and_saturates_for_loud() {
        assert_eq!(compute_normalized_rms(&[], 0), 0.0);
        let loud = vec![30_000i16; 64];
        assert!(compute_normalized_rms(&loud, 64) > 0.99);
        let silent = vec![0i16; 64];
        assert_eq!(compute_normalized_rms(&silent, 64), 0.0);
    }
}
