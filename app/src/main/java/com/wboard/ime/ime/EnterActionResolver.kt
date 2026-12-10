package com.wboard.ime.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Resolves what the Enter (↵) key should do for a given editor, from its
 * [EditorInfo.imeOptions] + [EditorInfo.inputType] alone. Pure logic, no
 * InputConnection, so the behavior matrix is unit-testable on the JVM.
 *
 * Why this exists (regression this fixes): many search/URL fields (e.g. the
 * Shopee search bar, Chrome omnibox-style fields, Flutter/RN text inputs)
 * either
 *  - declare `IME_ACTION_SEARCH`/`IME_ACTION_GO` while also being flagged
 *    multiline ([InputType.TYPE_TEXT_FLAG_MULTI_LINE] plus the
 *    `IME_FLAG_NO_ENTER_ACTION` bit `TextView` auto-adds for multiline
 *    views), or
 *  - declare no IME action at all (`UNSPECIFIED`/`NONE`) and instead listen
 *    for a hardware-style `KEYCODE_ENTER` key event.
 * The old code fell through to `commitText("\n")` in both cases, so Enter
 * inserted a newline instead of searching/going.
 *
 * Precedence (mirrors AOSP/Gboard conventions, and the documented rationale
 * of `IME_FLAG_NO_ENTER_ACTION` — avoiding *destructive* actions such as
 * sending a message by accident):
 *  1. A custom labelled action (`actionLabel` + `actionId`) always wins.
 *  2. SEARCH / GO always perform the editor action, even on multiline
 *     fields: searching/navigating is safe and idempotent, and the label
 *     ("Cari"/"Buka") tells the user exactly what Enter will do. The query
 *     can still wrap while typing.
 *  3. SEND / NEXT / PREVIOUS / DONE perform the editor action only when the
 *     field is single-line and `IME_FLAG_NO_ENTER_ACTION` is not set
 *     (WhatsApp-style multiline chat boxes set it, so Enter stays a newline
 *     there instead of accidentally sending). On a single-line field with
 *     the flag set, Enter is delivered as a key event (see 4).
 *  4. UNSPECIFIED / NONE / unknown action: multiline fields get a real
 *     newline; single-line fields get a `KEYCODE_ENTER` key event so the
 *     app (which typically only handles `onKeyDown(ENTER)` or its default
 *     TextView editor action) can decide — a `"\n"` is never committed into
 *     a single-line field.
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
        val maskedAction = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction =
            (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val isMultiLine =
            (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

        val customLabel = customActionLabel?.trim()?.takeIf { it.isNotEmpty() }
        if (customActionId != 0 && customLabel != null) {
            return Resolved(
                Kind.CUSTOM, Mode.EDITOR_ACTION, customActionId,
                customLabel.take(MAX_LABEL_LENGTH)
            )
        }

        return when (maskedAction) {
            EditorInfo.IME_ACTION_SEARCH -> Resolved(
                Kind.SEARCH, Mode.EDITOR_ACTION, maskedAction, LABEL_SEARCH
            )
            EditorInfo.IME_ACTION_GO -> Resolved(
                Kind.GO, Mode.EDITOR_ACTION, maskedAction, LABEL_GO
            )
            EditorInfo.IME_ACTION_SEND -> when {
                !isMultiLine && !noEnterAction -> Resolved(
                    Kind.SEND, Mode.EDITOR_ACTION, maskedAction, LABEL_SEND
                )
                isMultiLine -> newline()
                else -> enterKeyEvent()
            }
            EditorInfo.IME_ACTION_NEXT -> when {
                !isMultiLine && !noEnterAction -> Resolved(
                    Kind.NEXT, Mode.EDITOR_ACTION, maskedAction, LABEL_NEXT
                )
                isMultiLine -> newline()
                else -> enterKeyEvent()
            }
            EditorInfo.IME_ACTION_PREVIOUS -> when {
                !isMultiLine && !noEnterAction -> Resolved(
                    Kind.PREVIOUS, Mode.EDITOR_ACTION, maskedAction, LABEL_PREVIOUS
                )
                isMultiLine -> newline()
                else -> enterKeyEvent()
            }
            EditorInfo.IME_ACTION_DONE -> when {
                !isMultiLine && !noEnterAction -> Resolved(
                    Kind.DONE, Mode.EDITOR_ACTION, maskedAction, LABEL_DONE
                )
                isMultiLine -> newline()
                else -> enterKeyEvent()
            }
            // UNSPECIFIED, NONE, and any unknown/private action value.
            else -> if (isMultiLine) newline() else enterKeyEvent()
        }
    }

    private fun newline() = Resolved(Kind.NEWLINE, Mode.NEWLINE, 0, LABEL_NEWLINE)

    private fun enterKeyEvent() =
        Resolved(Kind.ENTER_KEY_EVENT, Mode.ENTER_KEY_EVENT, 0, LABEL_NEWLINE)

    const val LABEL_SEARCH = "Cari"
    const val LABEL_GO = "Buka"
    const val LABEL_SEND = "Kirim"
    const val LABEL_NEXT = "Lanjut"
    const val LABEL_PREVIOUS = "Kembali"
    const val LABEL_DONE = "Selesai"
    const val LABEL_NEWLINE = "↵"
    private const val MAX_LABEL_LENGTH = 16
}
