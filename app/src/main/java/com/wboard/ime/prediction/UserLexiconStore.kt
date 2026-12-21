package com.wboard.ime.prediction

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.wboard.ime.bridge.WBoardRust
import java.io.File

/**
 * File shell for the opt-in learned-word lexicon. Parse/validate/prune/
 * serialize rules live in Rust (`lexicon.rs`); this class only reads and
 * writes the private `user_lexicon.tsv` file (never backed up).
 *
 * Writes are debounced: records update the in-memory text immediately
 * (so loads always see them) and the file is flushed at most once per
 * [FLUSH_DELAY_MS] instead of a full read-parse-write cycle per word.
 * A flush first checks the file still matches what we last wrote, so a
 * wipe from Settings (a separate store instance) is never overwritten
 * by a stale pending flush.
 */
class UserLexiconStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, FILE_NAME)
    private val lock = Any()
    private val flushHandler = Handler(Looper.getMainLooper())

    // guarded by lock
    private var cachedText: String? = null
    private var lastFlushedText: String = ""
    private var dirty: Boolean = false

    fun load(): MutableMap<String, Int> {
        val map = LinkedHashMap<String, Int>()
        val text = synchronized(lock) {
            if (!dirty) cachedText = readText()
            cachedText
        } ?: return map
        if (!WBoardRust.available) return loadFallback(text, map)
        val packed = runCatching { WBoardRust.nativeParseUserLexicon(text) }.getOrDefault("")
        if (packed.isEmpty()) return loadFallback(text, map)
        for (record in packed.split(WBoardRust.SEP)) {
            val tab = record.indexOf('\t')
            if (tab <= 0) continue
            val word = record.substring(0, tab)
            val count = record.substring(tab + 1).toIntOrNull() ?: continue
            if (word.length >= 2 && count > 0) {
                map[word] = count
            }
        }
        return map
    }

    fun recordWord(word: String) {
        synchronized(lock) {
            if (cachedText == null) cachedText = readText().orEmpty()
            val current = cachedText.orEmpty()
            val updated = if (WBoardRust.available) {
                runCatching { WBoardRust.nativeRecordUserLexicon(current, word) }.getOrDefault("")
            } else {
                ""
            }
            val effective = updated.ifEmpty { recordFallback(current, word) }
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
            // External change (e.g. Settings wipe via another instance):
            // adopt the file's current content instead of overwriting it.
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
    private fun loadFallback(text: String, into: MutableMap<String, Int>): MutableMap<String, Int> {
        for (line in text.lineSequence()) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val word = line.substring(0, tab).trim().lowercase()
            val count = line.substring(tab + 1).trim().toIntOrNull() ?: continue
            if (word.length >= 2 && count > 0) into[word] = count
        }
        return into
    }

    private fun recordFallback(currentText: String, rawWord: String): String {
        val clean = rawWord.trim().lowercase()
        if (clean.length !in 2..36) return ""
        if (!clean.all { it.isLetter() || it == '-' }) return ""
        val entries = loadFallback(currentText, LinkedHashMap())
        entries[clean] = (entries[clean] ?: 0) + 1
        val kept = if (entries.size > MAX_ENTRIES) {
            entries.entries.sortedByDescending { it.value }.take(MAX_ENTRIES)
        } else {
            entries.entries
        }
        return kept.joinToString("") { "${it.key}\t${it.value}\n" }
    }

    private fun readText(): String? {
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    companion object {
        private const val FILE_NAME = "user_lexicon.tsv"
        private const val MAX_ENTRIES = 500
        private const val FLUSH_DELAY_MS = 800L
    }
}
