package com.wboard.ime.prediction

import android.content.Context
import java.io.File

/**
 * Private on-device text shortcuts store (trigger -> expansion).
 * Stored strictly in app-private filesDir (`user_shortcuts.tsv`),
 * excluded from cloud backups.
 */
class UserShortcutsStore(context: Context) {

    private val file: File = File(context.applicationContext.filesDir, FILE_NAME)

    @Synchronized
    fun load(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        runCatching {
            file.forEachLine(Charsets.UTF_8) { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab + 1 >= line.length) return@forEachLine
                val trigger = line.substring(0, tab).trim().lowercase()
                val expansion = line.substring(tab + 1).replace("\\n", "\n")
                if (trigger.isNotEmpty() && expansion.isNotEmpty()) {
                    out[trigger] = expansion
                }
            }
        }
        return out
    }

    @Synchronized
    fun saveAll(entries: Map<String, String>) {
        val sb = StringBuilder()
        for ((k, v) in entries) {
            val trigger = k.trim().lowercase()
            if (trigger.isEmpty() || v.isEmpty()) continue
            val encoded = v.replace("\n", "\\n")
            sb.append(trigger).append('\t').append(encoded).append('\n')
        }
        runCatching {
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            tmp.renameTo(file)
        }
    }

    @Synchronized
    fun put(trigger: String, expansion: String) {
        val clean = trigger.trim().lowercase()
        val value = expansion.trim()
        if (clean.isEmpty() || value.isEmpty()) return
        val current = LinkedHashMap(load())
        current[clean] = value
        saveAll(current)
    }

    @Synchronized
    fun remove(trigger: String) {
        val clean = trigger.trim().lowercase()
        val current = LinkedHashMap(load())
        if (current.remove(clean) != null) {
            saveAll(current)
        }
    }

    @Synchronized
    fun clear(): Int {
        val count = load().size
        if (file.exists()) file.delete()
        return count
    }

    @Synchronized
    fun exportTsv(): String = if (file.exists()) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""

    @Synchronized
    fun importTsv(tsv: String): Int {
        val merged = LinkedHashMap(load())
        var added = 0
        tsv.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab + 1 >= line.length) return@forEach
            val trigger = line.substring(0, tab).trim().lowercase()
            val expansion = line.substring(tab + 1).replace("\\n", "\n")
            if (trigger.isNotEmpty() && expansion.isNotEmpty()) {
                merged[trigger] = expansion
                added++
            }
        }
        saveAll(merged)
        return added
    }

    companion object {
        private const val FILE_NAME = "user_shortcuts.tsv"
    }
}
