//! JNI bridge to the Kotlin shell object `com.wboard.ime.bridge.WBoardRust`.
//! Only compiled for Android targets; host builds run the pure-Rust unit
//! tests in each module instead. Composite results cross as packed strings
//! (`\u{1F}` field separator) to keep the bridge surface tiny and stable.

use std::sync::Mutex;

use jni::objects::{JByteArray, JFloatArray, JIntArray, JObject, JShortArray, JString};
use jni::sys;
use jni::JNIEnv;

use crate::audio;
use crate::clipboard::{self, ClipboardHistoryStore};
use crate::device;
use crate::emoji;
use crate::enter;
use crate::layouts::{self, KeyboardMode};
use crate::lexicon;
use crate::prediction::IndonesianPredictionEngine;
use crate::prefs::{HapticIntensityKey, HeightPresetKey, OneHandedModeKey, ThemeModeKey};
use crate::privacy;
use crate::theme::{KeyboardTheme, ThemeMode};
use crate::updater;
use crate::voice_post;

const SEP: char = '\u{1F}';

fn rust_string(env: &mut JNIEnv, value: &JString) -> String {
    match env.get_string(value) {
        Ok(js) => js.into(),
        Err(_) => String::new(),
    }
}

fn java_string<'local>(env: &mut JNIEnv<'local>, value: &str) -> JString<'local> {
    // Never panic across the JNI boundary (panic = abort the IME
    // process): degrade to an empty / null string instead.
    match env.new_string(value) {
        Ok(s) => s,
        Err(_) => match env.new_string("") {
            Ok(s) => s,
            Err(_) => JString::from(JObject::default()),
        },
    }
}

fn catch_packed<F: FnOnce() -> String>(f: F) -> String {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).unwrap_or_default()
}

fn byte_array(env: &mut JNIEnv, array: &JByteArray) -> Vec<u8> {
    let len = env.get_array_length(array).unwrap_or(0).max(0) as usize;
    let mut buf = vec![0i8; len];
    if len > 0 {
        let _ = env.get_byte_array_region(array, 0, &mut buf);
    }
    buf.into_iter().map(|b| b as u8).collect()
}

fn float_array(env: &mut JNIEnv, array: &JFloatArray) -> Vec<f32> {
    let len = env.get_array_length(array).unwrap_or(0).max(0) as usize;
    let mut buf = vec![0.0f32; len];
    if len > 0 {
        let _ = env.get_float_array_region(array, 0, &mut buf);
    }
    buf
}

fn short_array(env: &mut JNIEnv, array: &JShortArray) -> Vec<i16> {
    let len = env.get_array_length(array).unwrap_or(0).max(0) as usize;
    let mut buf = vec![0i16; len];
    if len > 0 {
        let _ = env.get_short_array_region(array, 0, &mut buf);
    }
    buf
}

fn int_array_result<'local>(env: &mut JNIEnv<'local>, values: &[i32]) -> JIntArray<'local> {
    let array = match env.new_int_array(values.len() as i32) {
        Ok(array) => array,
        Err(_) => return JIntArray::from(JObject::default()),
    };
    if !values.is_empty() {
        let _ = env.set_int_array_region(&array, 0, values);
    }
    array
}

fn float_array_result<'local>(env: &mut JNIEnv<'local>, values: &[f32]) -> JFloatArray<'local> {
    let array = match env.new_float_array(values.len() as i32) {
        Ok(array) => array,
        Err(_) => return JFloatArray::from(JObject::default()),
    };
    if !values.is_empty() {
        let _ = env.set_float_array_region(&array, 0, values);
    }
    array
}

fn bool_from(jvalue: sys::jboolean) -> bool {
    jvalue != 0
}

// --- Theme / prefs ---------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeResolveTheme<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    mode_ordinal: sys::jint,
    is_system_night: sys::jboolean,
) -> JIntArray<'local> {
    let theme = KeyboardTheme::resolve(
        ThemeMode::from_ordinal(mode_ordinal),
        bool_from(is_system_night),
    );
    int_array_result(&mut env, &theme.to_jni_array())
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeThemeModeFromKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    key: JString<'local>,
) -> sys::jint {
    let key = rust_string(&mut env, &key);
    ThemeModeKey::from_key(&key) as i32
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeThemeModeKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    ordinal: sys::jint,
) -> JString<'local> {
    let key = ThemeModeKey::from_ordinal(ordinal).key();
    java_string(&mut env, key)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeHeightFromKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    key: JString<'local>,
) -> sys::jint {
    let key = rust_string(&mut env, &key);
    HeightPresetKey::from_key(&key) as i32
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeHeightKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    ordinal: sys::jint,
) -> JString<'local> {
    let key = HeightPresetKey::from_ordinal(ordinal).key();
    java_string(&mut env, key)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeHeightScale<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    ordinal: sys::jint,
) -> sys::jfloat {
    HeightPresetKey::from_ordinal(ordinal).scale()
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeHapticFromKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    key: JString<'local>,
) -> sys::jint {
    let key = rust_string(&mut env, &key);
    HapticIntensityKey::from_key(&key) as i32
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeHapticKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    ordinal: sys::jint,
) -> JString<'local> {
    let key = HapticIntensityKey::from_ordinal(ordinal).key();
    java_string(&mut env, key)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeHapticDurationMs<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    ordinal: sys::jint,
) -> sys::jint {
    HapticIntensityKey::from_ordinal(ordinal).duration_ms()
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeOneHandedFromKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    key: JString<'local>,
) -> sys::jint {
    let key = rust_string(&mut env, &key);
    OneHandedModeKey::from_key(&key) as i32
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeOneHandedKey<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    ordinal: sys::jint,
) -> JString<'local> {
    let key = OneHandedModeKey::from_ordinal(ordinal).key();
    java_string(&mut env, key)
}

// --- Layouts / enter / privacy ----------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeKeyboardRows<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    mode_ordinal: sys::jint,
    show_number_row: sys::jboolean,
) -> JString<'local> {
    let rows = layouts::rows_for(
        KeyboardMode::from_ordinal(mode_ordinal),
        bool_from(show_number_row),
    );
    java_string(&mut env, &layouts::pack_rows(&rows))
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeResolveEnter<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    ime_options: sys::jint,
    input_type: sys::jint,
    custom_action_id: sys::jint,
    custom_action_label: JString<'local>,
) -> JString<'local> {
    let label = rust_string(&mut env, &custom_action_label);
    let label_ref = if label.is_empty() {
        None
    } else {
        Some(label.as_str())
    };
    let resolved = enter::resolve(ime_options, input_type, custom_action_id, label_ref);
    java_string(&mut env, &enter::pack(&resolved))
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeEvaluatePrivacy<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    has_editor_info: sys::jboolean,
    input_type: sys::jint,
    ime_options: sys::jint,
    action_id: sys::jint,
    has_action_label: sys::jboolean,
    private_options: JString<'local>,
) -> JIntArray<'local> {
    let private_options = rust_string(&mut env, &private_options);
    let policy = privacy::evaluate(
        bool_from(has_editor_info),
        input_type,
        ime_options,
        action_id,
        bool_from(has_action_label),
        &private_options,
    );
    int_array_result(&mut env, &policy.to_jni_array())
}

// --- Prediction engine (stateful handle) ------------------------------------

fn engine_from(handle: sys::jlong) -> Option<&'static Mutex<IndonesianPredictionEngine>> {
    if handle == 0 {
        return None;
    }
    Some(unsafe { &*(handle as *const Mutex<IndonesianPredictionEngine>) })
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionCreate<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
) -> sys::jlong {
    let boxed = Box::new(Mutex::new(IndonesianPredictionEngine::new()));
    Box::into_raw(boxed) as sys::jlong
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionFree<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(
                handle as *mut Mutex<IndonesianPredictionEngine>,
            ));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionLoad<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    unigrams: JByteArray<'local>,
    bigrams: JByteArray<'local>,
    shorthands: JByteArray<'local>,
    trigrams: JByteArray<'local>,
) -> sys::jboolean {
    let Some(engine) = engine_from(handle) else {
        return 0;
    };
    let unigrams = String::from_utf8_lossy(&byte_array(&mut env, &unigrams)).into_owned();
    let bigrams = String::from_utf8_lossy(&byte_array(&mut env, &bigrams)).into_owned();
    let shorthands = String::from_utf8_lossy(&byte_array(&mut env, &shorthands)).into_owned();
    let trigrams = String::from_utf8_lossy(&byte_array(&mut env, &trigrams)).into_owned();
    let mut engine = engine.lock().unwrap_or_else(|p| p.into_inner());
    engine.load_from_texts_with_trigrams(
        &unigrams,
        Some(&bigrams),
        Some(&shorthands),
        Some(&trigrams),
    );
    engine.is_loaded() as sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionSetUserWords<
    'local,
>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    tsv: JString<'local>,
) {
    let Some(engine) = engine_from(handle) else {
        return;
    };
    let tsv = rust_string(&mut env, &tsv);
    let lexicon = lexicon::UserLexicon::parse(&tsv);
    let words: Vec<(String, i32)> = lexicon.entries().to_vec();
    let mut engine = engine.lock().unwrap_or_else(|p| p.into_inner());
    engine.set_user_words(&words);
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionRecordWord<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    word: JString<'local>,
) {
    let Some(engine) = engine_from(handle) else {
        return;
    };
    let word = rust_string(&mut env, &word);
    let mut engine = engine.lock().unwrap_or_else(|p| p.into_inner());
    engine.record_user_word(&word);
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionRecordWordPair<
    'local,
>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    previous: JString<'local>,
    word: JString<'local>,
) {
    let Some(engine) = engine_from(handle) else {
        return;
    };
    let previous = rust_string(&mut env, &previous);
    let word = rust_string(&mut env, &word);
    let mut engine = engine.lock().unwrap_or_else(|p| p.into_inner());
    engine.record_user_word_pair(&previous, &word);
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionSetUserBigrams<
    'local,
>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    tsv: JString<'local>,
) {
    let Some(engine) = engine_from(handle) else {
        return;
    };
    let tsv = rust_string(&mut env, &tsv);
    let lexicon = lexicon::UserBigramLexicon::parse(&tsv);
    let pairs: Vec<(String, String, i32)> = lexicon
        .entries()
        .iter()
        .map(|((prev, word), count)| (prev.clone(), word.clone(), *count))
        .collect();
    let mut engine = engine.lock().unwrap_or_else(|p| p.into_inner());
    engine.set_user_word_pairs(&pairs);
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionClearUserWords<
    'local,
>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
) {
    let Some(engine) = engine_from(handle) else {
        return;
    };
    let mut engine = engine.lock().unwrap_or_else(|p| p.into_inner());
    engine.clear_user_words();
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionIsLoaded<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
) -> sys::jboolean {
    match engine_from(handle) {
        Some(engine) => {
            engine.lock().unwrap_or_else(|p| p.into_inner()).is_loaded() as sys::jboolean
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictionSuggest<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    composing: JString<'local>,
    previous_word: JString<'local>,
    previous_previous_word: JString<'local>,
    max_results: sys::jint,
    enable_shorthand: sys::jboolean,
    enable_autocorrect: sys::jboolean,
) -> JString<'local> {
    let composing = rust_string(&mut env, &composing);
    let previous_word = rust_string(&mut env, &previous_word);
    let previous_previous_word = rust_string(&mut env, &previous_previous_word);
    let packed = catch_packed(|| match engine_from(handle) {
        Some(engine) => {
            let engine = engine.lock().unwrap_or_else(|p| p.into_inner());
            let previous_ref = if previous_word.is_empty() {
                // Kotlin passes null previousWord as ""; one nuance: a
                // whitespace-only previous word is normalized inside
                // follower_freq_for, and empty == absent there too.
                None
            } else {
                Some(previous_word.as_str())
            };
            let previous_previous_ref = if previous_previous_word.is_empty() {
                None
            } else {
                Some(previous_previous_word.as_str())
            };
            let result = engine.suggest_with_context(
                &composing,
                previous_ref,
                previous_previous_ref,
                max_results.max(0) as usize,
                bool_from(enable_shorthand),
                bool_from(enable_autocorrect),
            );
            // Single pre-sized String instead of Vec<String> clones + join.
            let mut packed = String::with_capacity(64 + result.suggestions.len() * 24);
            packed.push_str(result.auto_commit_candidate.as_deref().unwrap_or_default());
            packed.push(SEP);
            packed.push_str(&result.suggestions.len().to_string());
            for suggestion in &result.suggestions {
                packed.push(SEP);
                packed.push_str(&suggestion.text);
                packed.push(SEP);
                packed.push_str(if suggestion.is_correction { "1" } else { "0" });
                packed.push(SEP);
                packed.push_str(if suggestion.is_verbatim { "1" } else { "0" });
            }
            packed
        }
        None => String::new(),
    });
    java_string(&mut env, &packed)
}

// --- Clipboard store (stateful handle) --------------------------------------

fn clipboard_from(handle: sys::jlong) -> Option<&'static Mutex<ClipboardHistoryStore>> {
    if handle == 0 {
        return None;
    }
    Some(unsafe { &*(handle as *const Mutex<ClipboardHistoryStore>) })
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardCreate<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    max_items: sys::jint,
) -> sys::jlong {
    let max = if max_items > 0 {
        max_items as usize
    } else {
        crate::clipboard::DEFAULT_MAX_ITEMS
    };
    let boxed = Box::new(Mutex::new(ClipboardHistoryStore::new(max)));
    Box::into_raw(boxed) as sys::jlong
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardFree<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut Mutex<ClipboardHistoryStore>));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardRecord<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    text: JString<'local>,
    is_sensitive: sys::jboolean,
) -> sys::jboolean {
    let Some(store) = clipboard_from(handle) else {
        return 0;
    };
    let text = rust_string(&mut env, &text);
    let mut store = store.lock().unwrap_or_else(|p| p.into_inner());
    store.record_clip(Some(&text), bool_from(is_sensitive)) as sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardItems<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
) -> JString<'local> {
    let packed = match clipboard_from(handle) {
        Some(store) => {
            let store = store.lock().unwrap_or_else(|p| p.into_inner());
            clipboard::pack_items(&store.items(), store.pinned_set())
        }
        None => String::new(),
    };
    java_string(&mut env, &packed)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardRemove<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    text: JString<'local>,
) {
    let Some(store) = clipboard_from(handle) else {
        return;
    };
    let text = rust_string(&mut env, &text);
    let mut store = store.lock().unwrap_or_else(|p| p.into_inner());
    store.remove(&text);
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardTogglePin<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
    text: JString<'local>,
) -> sys::jboolean {
    let Some(store) = clipboard_from(handle) else {
        return 0;
    };
    let text = rust_string(&mut env, &text);
    let mut store = store.lock().unwrap_or_else(|p| p.into_inner());
    store.toggle_pin(&text) as sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeClipboardClear<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: sys::jlong,
) {
    let Some(store) = clipboard_from(handle) else {
        return;
    };
    let mut store = store.lock().unwrap_or_else(|p| p.into_inner());
    store.clear();
}

// --- User lexicon / voice / device / audio / updater -------------------------

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeParseUserLexicon<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    text: JString<'local>,
) -> JString<'local> {
    let text = rust_string(&mut env, &text);
    let lexicon = lexicon::UserLexicon::parse(&text);
    let records: Vec<String> = lexicon
        .entries()
        .iter()
        .map(|(word, count)| format!("{word}\t{count}"))
        .collect();
    java_string(&mut env, &records.join(&SEP.to_string()))
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeRecordUserLexicon<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    text: JString<'local>,
    word: JString<'local>,
) -> JString<'local> {
    let text = rust_string(&mut env, &text);
    let word = rust_string(&mut env, &word);
    let updated = lexicon::record_word_in_tsv(&text, &word);
    java_string(&mut env, &updated)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeParseUserBigrams<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    text: JString<'local>,
) -> JString<'local> {
    let text = rust_string(&mut env, &text);
    let lexicon = lexicon::UserBigramLexicon::parse(&text);
    let records: Vec<String> = lexicon
        .entries()
        .iter()
        .map(|((prev, word), count)| format!("{prev}\t{word}\t{count}"))
        .collect();
    java_string(&mut env, &records.join(&SEP.to_string()))
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeRecordUserBigram<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    text: JString<'local>,
    previous: JString<'local>,
    word: JString<'local>,
) -> JString<'local> {
    let text = rust_string(&mut env, &text);
    let previous = rust_string(&mut env, &previous);
    let word = rust_string(&mut env, &word);
    let updated = lexicon::record_pair_in_tsv(&text, &previous, &word);
    java_string(&mut env, &updated)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeProcessVoiceText<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    raw_text: JString<'local>,
    apply_punctuation: sys::jboolean,
    capitalize_first: sys::jboolean,
) -> JString<'local> {
    let raw_text = rust_string(&mut env, &raw_text);
    let processed = voice_post::process(
        &raw_text,
        bool_from(apply_punctuation),
        bool_from(capitalize_first),
    );
    java_string(&mut env, &processed)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeEvaluateDevice<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    total_ram_gb: sys::jfloat,
    cpu_cores: sys::jint,
    is_64_bit: sys::jboolean,
) -> JString<'local> {
    let report = device::evaluate(total_ram_gb, cpu_cores, bool_from(is_64_bit));
    let packed = format!(
        "{}{}{}",
        report.optimal_model.id(),
        SEP,
        report.max_supported_model.id()
    );
    java_string(&mut env, &packed)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeModelVariants<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
) -> JString<'local> {
    java_string(&mut env, &device::pack_model_variants())
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeComputeRms<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    samples: JShortArray<'local>,
    count: sys::jint,
) -> sys::jfloat {
    let samples = short_array(&mut env, &samples);
    audio::compute_normalized_rms(&samples, count.max(0) as usize)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeTrimSilence<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    samples: JFloatArray<'local>,
    threshold: sys::jfloat,
) -> JFloatArray<'local> {
    let samples = float_array(&mut env, &samples);
    let trimmed = audio::trim_silence(&samples, threshold);
    float_array_result(&mut env, &trimmed)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeSanitizeTranscript<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    raw_text: JString<'local>,
) -> JString<'local> {
    let raw_text = rust_string(&mut env, &raw_text);
    java_string(&mut env, &audio::sanitize_transcript(&raw_text))
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeParseManifest<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    raw_json: JString<'local>,
) -> JString<'local> {
    let raw_json = rust_string(&mut env, &raw_json);
    let packed = match updater::parse_manifest(&raw_json) {
        Ok(info) => updater::pack_manifest(&info),
        Err(_) => String::new(),
    };
    java_string(&mut env, &packed)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeIsSafeApkUrl<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    url: JString<'local>,
) -> sys::jboolean {
    let url = rust_string(&mut env, &url);
    updater::is_safe_apk_url(&url) as sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativeExtractSmartChip<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    text: JString<'local>,
) -> JString<'local> {
    let text = rust_string(&mut env, &text);
    let packed = match clipboard::extract_smart_chip(&text) {
        Some((kind, value)) => format!("{kind}{SEP}{value}"),
        None => String::new(),
    };
    java_string(&mut env, &packed)
}

#[no_mangle]
pub extern "system" fn Java_com_wboard_ime_bridge_WBoardRust_nativePredictEmoji<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    word: JString<'local>,
) -> JString<'local> {
    let word = rust_string(&mut env, &word);
    java_string(&mut env, emoji::predict_emoji(&word))
}
