package com.wboard.ime.voice

import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust audio helpers (`audio.rs`): RMS normalization,
 * silence trimming, and transcript sanitizing run in Rust.
 */
object WhisperAudioProcessor {

    const val SAMPLE_RATE_HZ = 16000

    fun computeNormalizedRms(pcmChunk: ShortArray, count: Int): Float =
        WBoardRust.nativeComputeRms(pcmChunk, count)

    fun trimSilence(
        samples: FloatArray,
        threshold: Float = 0.012f
    ): FloatArray = WBoardRust.nativeTrimSilence(samples, threshold)

    fun sanitizeTranscript(raw: String): String =
        WBoardRust.nativeSanitizeTranscript(raw)
}
