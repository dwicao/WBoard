package com.wboard.ime.ime

import com.wboard.ime.bridge.WBoardRust

object KeyCode {
    const val SHIFT = -1
    const val BACKSPACE = -2
    const val SPACE = -3
    const val ENTER = -4
    const val MODE_SYMBOLS = -5
    const val MODE_ALPHA = -6
    const val MODE_MORE_SYMBOLS = -7
}

enum class KeyboardMode {
    ALPHA,
    SYMBOLS,
    MORE_SYMBOLS,
    NUMERIC
}

enum class ShiftState {
    OFF,
    ONCE,
    CAPS_LOCK
}

enum class HoldAction {
    NONE,
    CLIPBOARD,
    VOICE,
    SETTINGS
}

data class KeySpec(
    val code: Int,
    val label: String,
    val weight: Float = 1.0f,
    val isSpecial: Boolean = false,
    val isAccent: Boolean = false,
    val hint: String? = null,
    val longPressOptions: List<String> = emptyList(),
    val holdAction: HoldAction = HoldAction.NONE
)

/**
 * Layout tables live in the Rust core (`layouts.rs`); this facade unpacks
 * the packed rows the JNI bridge returns. Wire format: rows by `\u001E`,
 * keys by `\u001F`, fields by `\u001D`, long-press options by `\u001C`;
 * fields are code, label, weight, isSpecial, isAccent, hint,
 * holdAction ordinal, options.
 */
object KeyboardLayouts {

    fun rowsFor(mode: KeyboardMode, showNumberRow: Boolean): List<List<KeySpec>> {
        val packed = WBoardRust.nativeKeyboardRows(mode.ordinal, showNumberRow)
        if (packed.isEmpty()) return emptyList()
        return packed.split('\u001E').map { rowPacked ->
            if (rowPacked.isEmpty()) {
                emptyList()
            } else {
                rowPacked.split('\u001F').map { keyPacked ->
                    val fields = keyPacked.split('\u001D')
                    KeySpec(
                        code = fields[0].toInt(),
                        label = fields[1],
                        weight = fields[2].toFloat(),
                        isSpecial = fields[3] == "1",
                        isAccent = fields[4] == "1",
                        hint = fields[5].takeIf { it.isNotEmpty() },
                        holdAction = HoldAction.entries.getOrElse(fields[6].toInt()) { HoldAction.NONE },
                        longPressOptions = if (fields.size > 7 && fields[7].isNotEmpty()) {
                            fields[7].split('\u001C')
                        } else {
                            emptyList()
                        }
                    )
                }
            }
        }
    }
}
