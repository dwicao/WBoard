package com.wboard.ime.voice

import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust voice post-processor (`voice_post.rs`): spoken
 * Indonesian punctuation commands, spacing cleanup, and sentence-start
 * capitalization all run in Rust.
 */
object IndonesianVoicePostProcessor {

    fun process(
        rawText: String,
        applyPunctuationCommands: Boolean,
        capitalizeFirst: Boolean = false
    ): String = WBoardRust.nativeProcessVoiceText(
        rawText,
        applyPunctuationCommands,
        capitalizeFirst
    )
}
