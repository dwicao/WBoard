package com.wboard.ime.clipboard

import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust in-memory clipboard store (`clipboard.rs`):
 * MRU ordering, caps, pinning, and sensitive-clip rejection run in Rust
 * behind a JNI handle; the store is still strictly RAM-only for the IME
 * session. Items cross the bridge in a length-prefixed record format
 * (`<pinned><char-count>:<text>`), so clip text containing separators,
 * newlines, or colons can never corrupt the channel. When the Rust
 * library is unavailable a small Kotlin list mirrors the semantics so
 * the clipboard panel keeps working.
 */
class ClipboardHistoryStore(private val maxItems: Int = DEFAULT_MAX_ITEMS) : AutoCloseable {

    data class Item(val text: String, val isPinned: Boolean)

    private val handle: Long = if (WBoardRust.available) {
        runCatching { WBoardRust.nativeClipboardCreate(maxItems) }.getOrDefault(0L)
    } else {
        0L
    }

    // Fallback storage, only used when handle == 0.
    private val fallbackEntries = ArrayDeque<String>()
    private val fallbackPinned = HashSet<String>()

    @Synchronized
    fun recordClip(rawText: String?, isSensitive: Boolean = false): Boolean {
        if (rawText == null || isSensitive) return false
        if (handle == 0L) return recordFallback(rawText)
        return runCatching {
            WBoardRust.nativeClipboardRecord(handle, rawText, isSensitive)
        }.getOrDefault(false)
    }

    private fun recordFallback(text: String): Boolean {
        if (text.isBlank() || text.length > MAX_CLIP_CHARS) return false
        fallbackEntries.remove(text)
        fallbackEntries.addFirst(text)
        while (fallbackEntries.size > maxItems) {
            val victim = fallbackEntries.lastOrNull { it !in fallbackPinned } ?: break
            fallbackEntries.remove(victim)
        }
        return true
    }

    @Synchronized
    fun items(): List<String> = itemsDetailed().map { it.text }

    @Synchronized
    fun itemsDetailed(): List<Item> {
        if (handle == 0L) {
            val pinned = fallbackEntries.filter { it in fallbackPinned }
            val rest = fallbackEntries.filter { it !in fallbackPinned }
            return (pinned + rest).map { Item(it, it in fallbackPinned) }
        }
        val packed = runCatching {
            WBoardRust.nativeClipboardItems(handle)
        }.getOrDefault("")
        if (packed.isEmpty()) return emptyList()
        return unpackItems(packed)
    }

    @Synchronized
    fun togglePin(text: String): Boolean {
        if (handle == 0L) {
            if (text !in fallbackEntries) return false
            return if (fallbackPinned.remove(text)) {
                false
            } else {
                fallbackPinned.add(text)
                true
            }
        }
        return runCatching {
            WBoardRust.nativeClipboardTogglePin(handle, text)
        }.getOrDefault(false)
    }

    @Synchronized
    fun remove(text: String) {
        if (handle == 0L) {
            fallbackEntries.remove(text)
            fallbackPinned.remove(text)
            return
        }
        runCatching { WBoardRust.nativeClipboardRemove(handle, text) }
    }

    @Synchronized
    fun clear() {
        if (handle == 0L) {
            fallbackEntries.retainAll(fallbackPinned)
            return
        }
        runCatching { WBoardRust.nativeClipboardClear(handle) }
    }

    override fun close() {
        if (handle != 0L) {
            runCatching { WBoardRust.nativeClipboardFree(handle) }
        }
    }

    companion object {
        const val DEFAULT_MAX_ITEMS = 15
        const val MAX_CLIP_CHARS = 4096

        /** Parses `<pinned><codePointCount>:<text>` records; stops at the first malformed record. */
        fun unpackItems(packed: String): List<Item> {
            val out = ArrayList<Item>()
            var i = 0
            while (i < packed.length) {
                val pinned = packed[i] == '1'
                i++
                var count = 0
                var sawDigit = false
                while (i < packed.length && packed[i].isDigit()) {
                    count = count * 10 + (packed[i] - '0')
                    sawDigit = true
                    i++
                }
                if (!sawDigit || i >= packed.length || packed[i] != ':') break
                i++
                var end = i
                var taken = 0
                while (taken < count && end < packed.length) {
                    end += Character.charCount(packed.codePointAt(end))
                    taken++
                }
                if (taken < count) break
                out.add(Item(packed.substring(i, end), pinned))
                i = end
            }
            return out
        }
    }
}
