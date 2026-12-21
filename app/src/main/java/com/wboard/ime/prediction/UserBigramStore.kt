package com.wboard.ime.prediction

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.wboard.ime.bridge.WBoardRust
import java.io.File

/**
 * File shell for personal bigram learning (`user_bigrams.tsv`:
 * `prev<TAB>word<TAB>count` lines). Parse/validate/prune/serialize rules
 * live in Rust (`lexicon.rs`); this class only reads and writes the
 * private file (never backed up), mirroring [UserLexiconStore] —
 * including debounced writes (records update memory immediately, the
 * file flushes at most once per [FLUSH_DELAY_MS], and a flush never
 * overwrites an external change such as a Settings wipe).
 */
class UserBigramStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, FILE_NAME)
    private val lock = Any()
    private val flushHandler = Handler(Looper.getMainLooper())

    // guarded by lock
    private var cachedText: String? = null
    private var lastFlushedText: String = ""
    private var dirty: Boolean = false

    fun load(): MutableMap<Pair<String, String>, Int> {
        val map = LinkedHashMap<Pair<String, String>, Int>()
        val text = synchronized(lock) {
            if (!dirty) cachedText = readText()
            cachedText
        } ?: return map
        if (!WBoardRust.available) return loadFallback(text, map)
        val packed = runCatching { WBoardRust.nativeParseUserBigrams(text) }.getOrDefault("")
        if (packed.isEmpty()) return loadFallback(text, map)
        for (record in packed.split(WBoardRust.SEP)) {
            val parts = record.split('\t')
            if (parts.size < 3) continue
            val count = parts[2].toIntOrNull() ?: continue
            if (validWord(parts[0]) && validWord(parts[1]) && count > 0) {
                map[parts[0] to parts[1]] = count
            }
        }
        return map
    }

    fun recordPair(previous: String, word: String) {
        synchronized(lock) {
            if (cachedText == null) cachedText = readText().orEmpty()
            val current = cachedText.orEmpty()
            val updated = if (WBoardRust.available) {
                runCatching { WBoardRust.nativeRecordUserBigram(current, previous, word) }
                    .getOrDefault("")
            } else {
                ""
            }
            val effective = updated.ifEmpty { recordFallback(current, previous, word) }
            if (effective.isEmpty() || effective == current) return
            cachedText = effective
            dirty = true
        }
        scheduleFlush()
    }

    fun clear(): Int {
        val count = load().size
        flushHandler.removeCallbacks(flushRunnable)
        synchronized(lock) {
            cachedText = ""
            lastFlushedText = ""
            dirty = false
        }
        if (file.exists()) {
            file.delete()
        }
        return count
    }

    private val flushRunnable = Runnable { flush() }

    private fun scheduleFlush() {
        flushHandler.removeCallbacks(flushRunnable)
        flushHandler.postDelayed(flushRunnable, FLUSH_DELAY_MS)
    }

    private fun flush() {
        synchronized(lock) {
            if (!dirty) return
            val pending = cachedText.orEmpty()
            val onDisk = readText().orEmpty()
            if (onDisk != lastFlushedText) {
                cachedText = onDisk
                dirty = false
                return
            }
            runCatching {
                file.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(pending)
                }
            }
            lastFlushedText = pending
            dirty = false
        }
    }

    // Fallbacks used only when libwboard_core.so is unavailable.
    private fun loadFallback(text: String, into: MutableMap<Pair<String, String>, Int>): MutableMap<Pair<String, String>, Int> {
        for (line in text.lineSequence()) {
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val prev = parts[0].trim().lowercase()
            val word = parts[1].trim().lowercase()
            val count = parts[2].trim().toIntOrNull() ?: continue
            if (validWord(prev) && validWord(word) && count > 0) {
                into[prev to word] = count
            }
        }
        return into
    }

    private fun recordFallback(currentText: String, rawPrevious: String, rawWord: String): String {
        val prev = rawPrevious.trim().lowercase()
        val word = rawWord.trim().lowercase()
        if (!validWord(prev) || !validWord(word)) return ""
        val entries = loadFallback(currentText, LinkedHashMap())
        val key = prev to word
        entries[key] = (entries[key] ?: 0) + 1
        val kept = if (entries.size > MAX_ENTRIES) {
            entries.entries.sortedByDescending { it.value }.take(MAX_ENTRIES)
        } else {
            entries.entries
        }
        return kept.joinToString("") { "${it.key.first}\t${it.key.second}\t${it.value}\n" }
    }

    private fun validWord(word: String): Boolean =
        word.length in 2..36 && word.all { it.isLetter() || it == '-' }

    private fun readText(): String? {
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    companion object {
        private const val FILE_NAME = "user_bigrams.tsv"
        private const val MAX_ENTRIES = 2000
        private const val FLUSH_DELAY_MS = 800L
    }
}
