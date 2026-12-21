package com.wboard.ime.ime

import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust Enter resolver (`enter.rs`): the full
 * editor-action precedence matrix (custom label > SEARCH/GO always >
 * SEND/NEXT/PREVIOUS/DONE single-line only > newline vs KEYCODE_ENTER) is
 * decided in Rust; this only unpacks its packed result.
 */
object EnterActionResolver {

    enum class Kind {
        SEARCH, GO, SEND, NEXT, PREVIOUS, DONE, CUSTOM, NEWLINE, ENTER_KEY_EVENT
    }

    enum class Mode {
        EDITOR_ACTION, ENTER_KEY_EVENT, NEWLINE
    }

    data class Resolved(
        val kind: Kind,
        val mode: Mode,
        /** Action id for [Mode.EDITOR_ACTION]; 0 when not applicable. */
        val actionId: Int,
        val label: String
    ) {
        val isEditorAction: Boolean get() = mode == Mode.EDITOR_ACTION
    }

    fun resolve(
        imeOptions: Int,
        inputType: Int,
        customActionId: Int = 0,
        customActionLabel: String? = null
    ): Resolved {
        if (!WBoardRust.available) {
            // Degraded fallback: let the editor handle Enter itself.
            return Resolved(Kind.ENTER_KEY_EVENT, Mode.ENTER_KEY_EVENT, 0, "↵")
        }
        val packed = runCatching {
            WBoardRust.nativeResolveEnter(
                imeOptions,
                inputType,
                customActionId,
                customActionLabel ?: ""
            )
        }.getOrDefault("")
        val fields = packed.split(WBoardRust.SEP)
        if (fields.size < 4) {
            return Resolved(Kind.ENTER_KEY_EVENT, Mode.ENTER_KEY_EVENT, 0, "↵")
        }
        return Resolved(
            kind = Kind.entries.getOrElse(fields[0].toIntOrNull() ?: -1) { Kind.ENTER_KEY_EVENT },
            mode = Mode.entries.getOrElse(fields[1].toIntOrNull() ?: -1) { Mode.ENTER_KEY_EVENT },
            actionId = fields[2].toIntOrNull() ?: 0,
            label = fields[3]
        )
    }
}
