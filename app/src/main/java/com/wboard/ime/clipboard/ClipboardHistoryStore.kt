package com.wboard.ime.clipboard

import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust in-memory clipboard store (`clipboard.rs`):
 * MRU ordering, caps, and sensitive-clip rejection run in Rust behind a JNI
 * handle; the store is still strictly RAM-only for the IME session.
 */
class ClipboardHistoryStore(private val maxItems: Int = DEFAULT_MAX_ITEMS) : AutoCloseable {

    private val handle: Long = WBoardRust.nativeClipboardCreate(maxItems)

    @Synchronized
    fun recordClip(rawText: String?, isSensitive: Boolean = false): Boolean {
        if (handle == 0L || rawText == null) return false
        return WBoardRust.nativeClipboardRecord(handle, rawText, isSensitive)
    }

    @Synchronized
    fun items(): List<String> {
        if (handle == 0L) return emptyList()
        val packed = WBoardRust.nativeClipboardItems(handle)
        if (packed.isEmpty()) return emptyList()
        return packed.split(WBoardRust.SEP)
    }

    @Synchronized
    fun remove(text: String) {
        if (handle != 0L) {
            WBoardRust.nativeClipboardRemove(handle, text)
        }
    }

    @Synchronized
    fun clear() {
        if (handle != 0L) {
            WBoardRust.nativeClipboardClear(handle)
        }
    }

    override fun close() {
        if (handle != 0L) {
            WBoardRust.nativeClipboardFree(handle)
        }
    }

    companion object {
        const val DEFAULT_MAX_ITEMS = 15
        const val MAX_CLIP_CHARS = 4096
    }
}
