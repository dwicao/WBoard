package com.wboard.ime.privacy

import android.view.inputmethod.EditorInfo
import com.wboard.ime.bridge.WBoardRust

/**
 * Shell facade over the Rust privacy evaluator (`privacy.rs`): this layer
 * only reads the raw `EditorInfo` ints; password/incognito/query-field
 * policy decisions are made in Rust.
 */
object PrivacyGuard {

    data class FieldPolicy(
        val isPasswordOrSensitive: Boolean,
        val allowPredictions: Boolean,
        val allowAutocorrect: Boolean,
        val allowLearning: Boolean,
        val allowVoiceInput: Boolean,
        val preferNumericLayout: Boolean
    )

    fun evaluate(editorInfo: EditorInfo?): FieldPolicy {
        // Fail-safe net: if the Rust policy engine cannot run, behave
        // like the permissive no-editor-info default (learning off),
        // never crash the IME while a field is binding.
        if (!WBoardRust.available) return PERMISSIVE
        val values = runCatching {
            if (editorInfo == null) {
                WBoardRust.nativeEvaluatePrivacy(false, 0, 0, 0, false, "")
            } else {
                WBoardRust.nativeEvaluatePrivacy(
                    true,
                    editorInfo.inputType,
                    editorInfo.imeOptions,
                    editorInfo.actionId,
                    !editorInfo.actionLabel.isNullOrBlank(),
                    editorInfo.privateImeOptions.orEmpty()
                )
            }
        }.getOrNull() ?: return PERMISSIVE
        return fromRustArray(values)
    }

    private val PERMISSIVE = FieldPolicy(
        isPasswordOrSensitive = false,
        allowPredictions = true,
        allowAutocorrect = true,
        allowLearning = false,
        allowVoiceInput = true,
        preferNumericLayout = false
    )

    private fun fromRustArray(values: IntArray): FieldPolicy {
        if (values.size < 6) return PERMISSIVE
        return FieldPolicy(
            isPasswordOrSensitive = values[0] != 0,
            allowPredictions = values[1] != 0,
            allowAutocorrect = values[2] != 0,
            allowLearning = values[3] != 0,
            allowVoiceInput = values[4] != 0,
            preferNumericLayout = values[5] != 0
        )
    }
}
