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
        val packed = WBoardRust.nativeResolveEnter(
            imeOptions,
            inputType,
            customActionId,
            customActionLabel ?: ""
        )
        val fields = packed.split(WBoardRust.SEP)
        return Resolved(
            kind = Kind.entries.getOrElse(fields[0].toInt()) { Kind.ENTER_KEY_EVENT },
            mode = Mode.entries.getOrElse(fields[1].toInt()) { Mode.ENTER_KEY_EVENT },
            actionId = fields[2].toInt(),
            label = fields[3]
        )
    }
}
