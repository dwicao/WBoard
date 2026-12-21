package com.wboard.ime.prediction

import android.content.Context
import com.wboard.ime.bridge.WBoardRust
import java.io.File

/**
 * File shell for the opt-in learned-word lexicon. Parse/validate/prune/
 * serialize rules live in Rust (`lexicon.rs`); this class only reads and
 * writes the private `user_lexicon.tsv` file (never backed up).
 */
class UserLexiconStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, FILE_NAME)

    fun load(): MutableMap<String, Int> {
        val map = LinkedHashMap<String, Int>()
        val text = readText() ?: return map
        val packed = WBoardRust.nativeParseUserLexicon(text)
        if (packed.isEmpty()) return map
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
        val current = readText().orEmpty()
        val updated = WBoardRust.nativeRecordUserLexicon(current, word)
        if (updated.isEmpty()) return
        runCatching {
            file.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(updated)
            }
        }
    }

    fun clear(): Int {
        val count = load().size
        if (file.exists()) {
            file.delete()
        }
        return count
    }

    private fun readText(): String? {
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    companion object {
        private const val FILE_NAME = "user_lexicon.tsv"
    }
}
