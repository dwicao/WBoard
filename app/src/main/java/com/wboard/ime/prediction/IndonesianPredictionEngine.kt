package com.wboard.ime.prediction

import com.wboard.ime.bridge.WBoardRust
import java.io.InputStream

/**
 * Shell facade over the Rust prediction engine (`prediction.rs`): the trie,
 * bigram/shorthand logic, clitic completion, and typo correction all run in
 * Rust behind a JNI handle; this class only moves dictionary bytes in and
 * unpacks suggestions out.
 */
class IndonesianPredictionEngine : AutoCloseable {

    data class Suggestion(
        val text: String,
        val isCorrection: Boolean = false,
        val isVerbatim: Boolean = false
    )

    data class PredictionResult(
        val suggestions: List<Suggestion>,
        val autoCommitCandidate: String?
    )

    private val handle: Long = WBoardRust.nativePredictionCreate()

    val isLoaded: Boolean
        get() = handle != 0L && WBoardRust.nativePredictionIsLoaded(handle)

    fun loadFromStreams(
        unigramStream: InputStream,
        bigramStream: InputStream?,
        shorthandStream: InputStream?,
        trigramStream: InputStream? = null
    ) {
        val unigrams = unigramStream.readBytes()
        val bigrams = bigramStream?.readBytes() ?: ByteArray(0)
        val shorthands = shorthandStream?.readBytes() ?: ByteArray(0)
        val trigrams = trigramStream?.readBytes() ?: ByteArray(0)
        if (handle != 0L) {
            WBoardRust.nativePredictionLoad(handle, unigrams, bigrams, shorthands, trigrams)
        }
    }

    fun setUserWords(words: Map<String, Int>) {
        if (handle == 0L) return
        val tsv = words.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        WBoardRust.nativePredictionSetUserWords(handle, tsv)
    }

    fun recordUserWord(word: String) {
        if (handle != 0L) {
            WBoardRust.nativePredictionRecordWord(handle, word)
        }
    }

    fun clearUserWords() {
        if (handle != 0L) {
            WBoardRust.nativePredictionClearUserWords(handle)
        }
    }

    fun suggest(
        composing: String,
        previousWord: String?,
        maxResults: Int = 3,
        enableShorthand: Boolean = true,
        enableAutocorrect: Boolean = true,
        previousPreviousWord: String? = null
    ): PredictionResult {
        if (handle == 0L || maxResults <= 0) {
            return PredictionResult(emptyList(), null)
        }
        val packed = WBoardRust.nativePredictionSuggest(
            handle,
            composing,
            previousWord ?: "",
            previousPreviousWord ?: "",
            maxResults,
            enableShorthand,
            enableAutocorrect
        )
        if (packed.isEmpty()) return PredictionResult(emptyList(), null)
        val fields = packed.split(WBoardRust.SEP)
        val autoCommit = fields[0].takeIf { it.isNotEmpty() }
        val count = fields[1].toIntOrNull() ?: 0
        val suggestions = ArrayList<Suggestion>(count)
        var index = 2
        repeat(count) {
            if (index + 2 < fields.size) {
                suggestions.add(
                    Suggestion(
                        text = fields[index],
                        isCorrection = fields[index + 1] == "1",
                        isVerbatim = fields[index + 2] == "1"
                    )
                )
            }
            index += 3
        }
        return PredictionResult(suggestions, autoCommit)
    }

    override fun close() {
        if (handle != 0L) {
            WBoardRust.nativePredictionFree(handle)
        }
    }
}
