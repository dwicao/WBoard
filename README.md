# WBoard

Minimalist, lightweight, privacy-first Android keyboard (IME) with native in-app **Indonesian (`id-ID`) voice input** and **on-device Indonesian text prediction**.

## Privacy & Security Architecture

- **No Background Network**: `INTERNET` is declared only for two explicit user actions in the companion app — tapping "Check for Updates" and downloading an offline Whisper model. The IME service itself never opens a socket, and no keystrokes, predictions, or analytics ever leave the device. There is no telemetry of any kind.
- **Zero Cloud Backups**: `android:allowBackup="false"`, `fullBackupContent`, and `dataExtractionRules` exclude all preferences and local files from cloud backup and device transfer.
- **Password & Incognito Shield (`PrivacyGuard`)**: Automatically disables text prediction, autocorrect, local word learning, and the voice microphone on password/PIN fields and honors `IME_FLAG_NO_PERSONALIZED_LEARNING` / incognito flags.
- **Fully On-Device Voice**: Indonesian dictation runs 100% offline with whisper.cpp (`WhisperVoiceController` + a locally downloaded GGML model verified by SHA-256). No cloud speech service is involved at any point.
- **Opt-In Local Learning**: Word learning is disabled by default; when enabled, it stays in private app storage (`filesDir/user_lexicon.tsv`, capped at 500 words) and can be wiped in one tap — wiping also rebuilds the in-memory engine immediately, so cleared words stop being suggested right away.
- **Clipboard History (Opt-In, RAM-Only)**: Session history is off by default and never touches disk. Clips flagged sensitive by password managers are skipped (detection requires Android 13+; on older versions the toggle stays off unless you enable it). Pinned clips stay on top and survive "clear".
- **Release Signing (Accepted Risk)**: Release APKs are signed with the public AOSP `testkey`, whose private key is known to everyone. That means any testkey-signed APK satisfies Android's same-signer check for updating WBoard (installing still requires your explicit tap). Treat the download source (GitHub Releases of this repo) as the trust anchor — the same trade-off every testkey-signed open-source build makes.

## Features

- **Ultra-Lightweight UI**: Canvas-rendered `WBoardKeyboardView` and `SuggestionStripView` with zero bloated UI frameworks (~minimal APK footprint).
- **Native Indonesian Prediction (`IndonesianPredictionEngine`)**:
  - Trie-based prefix completion over curated + corpus-ranked Indonesian vocabulary (`assets/dict/id_unigrams.tsv`, built by `scripts/build_real_corpus.py`; see `assets/dict/ATTRIBUTION.md`)
  - Bigram next-word prediction (`assets/dict/id_bigrams.tsv`, top-12 followers per context from real Indonesian corpora + hand-curated everyday pairs), also used to rank completions of the word being typed by the previous-word context; the previous word is normalized through shorthand expansion and clitic stripping (`yg` → `yang`, `rumahnya` → `rumah`) before lookup
  - Two-word (trigram) context (`assets/dict/id_trigrams.tsv`, top-10 followers per context from real Indonesian corpora + hand-curated phrases): the word before the previous one further boosts next-word predictions and completions (e.g. `terima kasih` → `banyak`, `aku mau` → `pergi`)
  - Indonesian shorthand expansion (`yg` → `yang`, `tdk` → `tidak`, etc. via `assets/dict/id_shorthands.tsv`)
  - QWERTY-proximity weighted Damerau-Levenshtein typo correction with immediate Backspace undo; two-edit typos on long words are suggested but never auto-committed, and unknown words (names, queries) always keep a verbatim chip
  - Autocorrect auto-commit is disabled in search/go/custom-action fields, so queries, product names, and URLs stay exactly as typed (completions remain tappable)
- **Native In-App Indonesian Voice Input**:
  - Inline listening bar with animated RMS audio level, `OFFLINE` / `ID` badge, and live partial transcription preview
  - Spoken Indonesian punctuation commands (`titik`, `koma`, `tanda tanya`, `tanda seru`, `baris baru`)
- **Ergonomics**:
  - Context-aware Enter key (`EnterActionResolver`): the key caption and behavior follow the editor's IME action — `Cari`/`Buka` perform the editor action even in multiline-flagged search fields (e.g. Shopee search), single-line fields with no declared action receive a `KEYCODE_ENTER` event instead of a newline, multiline chat boxes keep Enter as a newline, and custom app-labelled actions are shown/performed as-is
  - Light, Dark, AMOLED Black, and System Auto themes (the companion app follows the same preference)
  - Spacebar horizontal swipe for cursor movement
  - Long-press top row for digits (`1`–`0`) and `.` for punctuation, plus optional dedicated number row
  - Emoji page (from the symbols page 😀 key), paged suggestion strip (`›` cycles to the next candidates), clipboard pinning, key-press sound, haptic intensity, one-handed mode, and per-app keyboard height memory (drag the strip's top edge)
  - TalkBack support: every key, suggestion chip, and clipboard row is exposed as an accessibility node

## Project Structure

All application logic lives in a pure-Rust core; the Kotlin code is the thin
Android framework shell (IME service, Activities, custom Views, file/network
and audio IO) that every Android app needs, delegating decisions to Rust over
JNI (`com.wboard.ime.bridge.WBoardRust`).

- `crates/wboard-core/` — Rust core (`libwboard_core.so`): `prediction` (trie/bigram/shorthand/typo engine), `layouts`, `enter` (Enter-action resolver), `privacy` (field policy), `theme`, `prefs`, `clipboard`, `lexicon`, `voice_post`, `device`, `audio`, `updater`
- `app/src/main/java/com/wboard/ime/bridge/` — `WBoardRust` JNI entry object
- `app/src/main/java/com/wboard/ime/ime/` — `WBoardImeService`, `WBoardKeyboardView`, `SuggestionStripView` (shell facades over the Rust core)
- `app/src/main/java/com/wboard/ime/prediction/` — `IndonesianPredictionEngine`, `UserLexiconStore` facades
- `app/src/main/java/com/wboard/ime/voice/` — `WhisperVoiceController` / `WhisperModelManager` / `WhisperEngine` (whisper.cpp glue + facades over Rust post-processing/audio helpers), `MicPermission`
- `app/src/main/java/com/wboard/ime/download/` — `VerifiedDownloader` (shared SHA-256-verified streaming used by the updater and model downloads)
- `app/src/main/java/com/wboard/ime/privacy/` — `PrivacyGuard` facade
- `app/src/main/java/com/wboard/ime/prefs/` — `WBoardPrefs` (SharedPreferences storage; enum rules in Rust)
- `app/src/main/java/com/wboard/ime/ui/` — `MainActivity`, `SettingsActivity`, `KeyboardTheme` facade
- `app/src/main/assets/dict/` — Indonesian unigram, bigram, trigram, and shorthand TSV lexicons

The keyboard's bottom strip (IME window background and navigation bar) is
painted from the same Rust-resolved theme as the keys, and re-resolves live
when the system day/night mode flips — dark mode never leaves a white bar.

## Build & Test

Builds run on GitHub Actions (`.github/workflows/ci.yml`): JDK 17 + Android
SDK/NDK + pinned Rust 1.85.0 (`cargo fmt --check`, `cargo clippy -D warnings`,
`cargo test --locked`, `cargo audit`, then `cargo ndk` for
`arm64-v8a`/`armeabi-v7a`, a JNI symbol-parity check between `WBoardRust.kt`
and the built `.so` files) feeding `./gradlew assembleRelease`. Tagging `v*`
triggers the signed (AOSP testkey) release workflow. To build locally you
need the same pieces:

```bash
cargo fmt --manifest-path crates/wboard-core/Cargo.toml -- --check
cargo clippy --manifest-path crates/wboard-core/Cargo.toml --all-targets -- -D warnings
cargo test --locked --manifest-path crates/wboard-core/Cargo.toml
cd crates/wboard-core && cargo ndk -t arm64-v8a -t armeabi-v7a -o ../../app/src/main/jniLibs build --release
cd ../.. && ./gradlew assembleDebug
```
