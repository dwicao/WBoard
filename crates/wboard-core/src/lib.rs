//! WBoard core — all application logic lives here in pure Rust.
//!
//! The Android app keeps only the framework shell it cannot express in Rust
//! (InputMethodService, Activities, Views, AudioRecord, file/network IO) and
//! calls into this crate through the JNI bridge in `jni_bridge`.
//! Every module mirrors the behavior of the Kotlin implementation it replaced,
//! with the original unit tests ported alongside each module.

pub mod audio;
pub mod clipboard;
pub mod device;
pub mod emoji;
pub mod enter;
pub mod layouts;
pub mod lexicon;
pub mod prediction;
pub mod prefs;
pub mod privacy;
pub mod theme;
pub mod updater;
pub mod voice_post;

#[cfg(target_os = "android")]
pub mod jni_bridge;
