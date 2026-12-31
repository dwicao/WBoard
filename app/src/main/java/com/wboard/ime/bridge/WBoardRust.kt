package com.wboard.ime.bridge

/**
 * JNI entry point into `libwboard_core.so` (the Rust core in
 * `crates/wboard-core`). All application logic lives in Rust; this object is
 * only the hand-off surface the Android shell calls through.
 *
 * Composite results cross as packed strings with `\u001F` field separators
 * (see each Rust module for its layout). Clipboard items are the exception:
 * they use a length-prefixed record format so arbitrary clip text (including
 * the separator itself) cannot corrupt the channel.
 */
object WBoardRust {

    /**
     * True when `libwboard_core.so` loaded successfully. When false,
     * facades must use their Kotlin fallbacks instead of calling the
     * externals below (which would throw UnsatisfiedLinkError and take
     * the whole IME down with them). The load attempt itself must never
     * throw out of object init — that would poison every later access.
     */
    val available: Boolean = try {
        System.loadLibrary("wboard_core")
        true
    } catch (t: Throwable) {
        false
    }

    // --- Theme / prefs ---
    @JvmStatic external fun nativeResolveTheme(modeOrdinal: Int, isSystemNight: Boolean): IntArray
    @JvmStatic external fun nativeThemeModeFromKey(key: String): Int
    @JvmStatic external fun nativeThemeModeKey(ordinal: Int): String
    @JvmStatic external fun nativeHeightFromKey(key: String): Int
    @JvmStatic external fun nativeHeightKey(ordinal: Int): String
    @JvmStatic external fun nativeHeightScale(ordinal: Int): Float
    @JvmStatic external fun nativeHapticFromKey(key: String): Int
    @JvmStatic external fun nativeHapticKey(ordinal: Int): String
    @JvmStatic external fun nativeHapticDurationMs(ordinal: Int): Int
    @JvmStatic external fun nativeOneHandedFromKey(key: String): Int
    @JvmStatic external fun nativeOneHandedKey(ordinal: Int): String

    // --- Layouts / enter / privacy ---
    @JvmStatic external fun nativeKeyboardRows(modeOrdinal: Int, showNumberRow: Boolean): String
    @JvmStatic external fun nativeResolveEnter(
        imeOptions: Int,
        inputType: Int,
        customActionId: Int,
        customActionLabel: String
    ): String
    @JvmStatic external fun nativeEvaluatePrivacy(
        hasEditorInfo: Boolean,
        inputType: Int,
        imeOptions: Int,
        actionId: Int,
        hasActionLabel: Boolean,
        privateOptions: String
    ): IntArray

    // --- Prediction engine (stateful handle) ---
    @JvmStatic external fun nativePredictionCreate(): Long
    @JvmStatic external fun nativePredictionFree(handle: Long)
    @JvmStatic external fun nativePredictionLoad(
        handle: Long,
        unigrams: ByteArray,
        bigrams: ByteArray,
        shorthands: ByteArray,
        trigrams: ByteArray
    ): Boolean
    @JvmStatic external fun nativePredictionSetUserWords(handle: Long, tsv: String)
    @JvmStatic external fun nativePredictionRecordWord(handle: Long, word: String)
    @JvmStatic external fun nativePredictionRecordWordPair(handle: Long, previous: String, word: String)
    @JvmStatic external fun nativePredictionSetUserBigrams(handle: Long, tsv: String)
    @JvmStatic external fun nativePredictionClearUserWords(handle: Long)
    @JvmStatic external fun nativePredictionIsLoaded(handle: Long): Boolean
    @JvmStatic external fun nativePredictionSuggest(
        handle: Long,
        composing: String,
        previousWord: String,
        previousPreviousWord: String,
        maxResults: Int,
        enableShorthand: Boolean,
        enableAutocorrect: Boolean
    ): String

    // --- Clipboard store (stateful handle) ---
    @JvmStatic external fun nativeClipboardCreate(maxItems: Int): Long
    @JvmStatic external fun nativeClipboardFree(handle: Long)
    @JvmStatic external fun nativeClipboardRecord(handle: Long, text: String, isSensitive: Boolean): Boolean
    @JvmStatic external fun nativeClipboardItems(handle: Long): String
    @JvmStatic external fun nativeClipboardRemove(handle: Long, text: String)
    @JvmStatic external fun nativeClipboardClear(handle: Long)
    @JvmStatic external fun nativeClipboardTogglePin(handle: Long, text: String): Boolean

    // --- User lexicon / voice / device / audio / updater ---
    @JvmStatic external fun nativeParseUserLexicon(text: String): String
    @JvmStatic external fun nativeRecordUserLexicon(text: String, word: String): String
    @JvmStatic external fun nativeParseUserBigrams(text: String): String
    @JvmStatic external fun nativeRecordUserBigram(text: String, previous: String, word: String): String
    @JvmStatic external fun nativeProcessVoiceText(
        rawText: String,
        applyPunctuation: Boolean,
        capitalizeFirst: Boolean
    ): String
    @JvmStatic external fun nativeEvaluateDevice(ramGb: Float, cores: Int, is64Bit: Boolean): String
    @JvmStatic external fun nativeModelVariants(): String
    @JvmStatic external fun nativeComputeRms(samples: ShortArray, count: Int): Float
    @JvmStatic external fun nativeTrimSilence(samples: FloatArray, threshold: Float): FloatArray
    @JvmStatic external fun nativeSanitizeTranscript(rawText: String): String
    @JvmStatic external fun nativeParseManifest(rawJson: String): String
    @JvmStatic external fun nativeIsSafeApkUrl(url: String): Boolean
    @JvmStatic external fun nativeExtractSmartChip(text: String): String
    @JvmStatic external fun nativePredictEmoji(word: String): String

    /** Field separator used by every packed Rust result. */
    const val SEP: Char = '\u001F'
}
