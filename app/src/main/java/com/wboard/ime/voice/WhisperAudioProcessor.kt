package com.wboard.ime.voice

import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust audio helpers (`audio.rs`): RMS normalization,
 * silence trimming, and transcript sanitizing run in Rust.
 */
object WhisperAudioProcessor {

    const val SAMPLE_RATE_HZ = 16000

    fun computeNormalizedRms(pcmChunk: ShortArray, count: Int): Float {
        if (WBoardRust.available) {
            return runCatching { WBoardRust.nativeComputeRms(pcmChunk, count) }
                .getOrDefault(0f)
        }
        val usable = count.coerceIn(0, pcmChunk.size)
        if (usable == 0) return 0f
        var sumSq = 0.0
        for (i in 0 until usable) {
            val f = pcmChunk[i].toDouble() / 32768.0
            sumSq += f * f
        }
        val rms = kotlin.math.sqrt(sumSq / usable).toFloat()
        return ((rms - 0.004f) / 0.18f).coerceIn(0f, 1f)
    }

    fun trimSilence(
        samples: FloatArray,
        threshold: Float = 0.012f
    ): FloatArray {
        if (WBoardRust.available) {
            return runCatching { WBoardRust.nativeTrimSilence(samples, threshold) }
                .getOrDefault(FloatArray(0))
        }
        if (samples.isEmpty()) return FloatArray(0)
        val window = SAMPLE_RATE_HZ / 50
        var first = -1
        var last = 0
        var i = 0
        while (i < samples.size) {
            val end = minOf(i + window, samples.size)
            var sumSq = 0.0
            for (j in i until end) {
                sumSq += samples[j].toDouble() * samples[j].toDouble()
            }
            val rms = kotlin.math.sqrt(sumSq / (end - i)).toFloat()
            if (rms >= threshold) {
                if (first < 0) first = i
                last = end
            }
            i = end
        }
        if (first < 0) return FloatArray(0)
        if (last - first < SAMPLE_RATE_HZ / 4) return FloatArray(0)
        val start = maxOf(0, first - SAMPLE_RATE_HZ / 4)
        val stop = minOf(samples.size, last + SAMPLE_RATE_HZ / 4)
        return samples.copyOfRange(start, stop)
    }

    fun sanitizeTranscript(raw: String): String {
        if (WBoardRust.available) {
            return runCatching { WBoardRust.nativeSanitizeTranscript(raw) }
                .getOrDefault(raw.trim())
        }
        return raw
            .replace(Regex("\\[[^]]*]"), " ")
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace(Regex("\\*[^*]*\\*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
