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
    ): String {
        if (WBoardRust.available) {
            return runCatching {
                WBoardRust.nativeProcessVoiceText(
                    rawText,
                    applyPunctuationCommands,
                    capitalizeFirst
                )
            }.getOrDefault(rawText.trim())
        }
        // Degraded fallback (no spoken-punctuation conversion): trim,
        // collapse whitespace, optionally capitalize the first letter.
        val collapsed = rawText.trim().replace(Regex("\\s+"), " ")
        if (!capitalizeFirst || collapsed.isEmpty()) return collapsed
        val first = collapsed[0]
        return if (first.isLowerCase()) {
            first.uppercaseChar() + collapsed.substring(1)
        } else {
            collapsed
        }
    }
}
