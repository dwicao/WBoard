package com.wboard.ime.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnterActionResolverTest {

    private fun resolve(
        action: Int,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        imeFlags: Int = 0,
        customActionId: Int = 0,
        customLabel: String? = null
    ): EnterActionResolver.Resolved =
        EnterActionResolver.resolve(
            imeOptions = action or imeFlags,
            inputType = inputType,
            customActionId = customActionId,
            customActionLabel = customLabel
        )

    private val multiLine = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    // The auto-set bit TextView adds on multiline views.
    private val noEnter = EditorInfo.IME_FLAG_NO_ENTER_ACTION

    @Test
    fun search_singleLine_performsEditorActionWithCariLabel() {
        val res = resolve(EditorInfo.IME_ACTION_SEARCH)
        assertEquals(EnterActionResolver.Mode.EDITOR_ACTION, res.mode)
        assertEquals(EnterActionResolver.Kind.SEARCH, res.kind)
        assertEquals(EditorInfo.IME_ACTION_SEARCH, res.actionId)
        assertEquals("Cari", res.label)
        assertTrue(res.isEditorAction)
    }

    @Test
    fun search_multiLineWithNoEnterFlag_stillSearches_notNewline() {
        // Regression: Shopee-style search bars flagged multiline (which makes
        // TextView auto-add NO_ENTER_ACTION). Enter must search, not newline.
        val res = resolve(EditorInfo.IME_ACTION_SEARCH, multiLine, noEnter)
        assertEquals(EnterActionResolver.Mode.EDITOR_ACTION, res.mode)
        assertEquals("Cari", res.label)
    }

    @Test
    fun go_multiLine_stillGoes() {
        val res = resolve(EditorInfo.IME_ACTION_GO, multiLine, noEnter)
        assertEquals(EnterActionResolver.Mode.EDITOR_ACTION, res.mode)
        assertEquals("Buka", res.label)
    }

    @Test
    fun send_multiLineChatBox_staysNewline_notSend() {
        // WhatsApp-style: multiline + NO_ENTER_ACTION auto-set by TextView.
        val res = resolve(EditorInfo.IME_ACTION_SEND, multiLine, noEnter)
        assertEquals(EnterActionResolver.Mode.NEWLINE, res.mode)
        assertEquals("↵", res.label)
    }

    @Test
    fun send_singleLine_performsSend() {
        val res = resolve(EditorInfo.IME_ACTION_SEND)
        assertEquals(EnterActionResolver.Mode.EDITOR_ACTION, res.mode)
        assertEquals("Kirim", res.label)
    }

    @Test
    fun doneAndNext_singleLine_performEditorAction() {
        assertEquals("Selesai", resolve(EditorInfo.IME_ACTION_DONE).label)
        assertEquals(
            EnterActionResolver.Mode.EDITOR_ACTION,
            resolve(EditorInfo.IME_ACTION_DONE).mode
        )
        assertEquals("Lanjut", resolve(EditorInfo.IME_ACTION_NEXT).label)
        assertEquals(
            EnterActionResolver.Mode.EDITOR_ACTION,
            resolve(EditorInfo.IME_ACTION_NEXT).mode
        )
    }

    @Test
    fun previous_singleLine_performsEditorAction() {
        val res = resolve(EditorInfo.IME_ACTION_PREVIOUS)
        assertEquals(EnterActionResolver.Mode.EDITOR_ACTION, res.mode)
        assertEquals(EditorInfo.IME_ACTION_PREVIOUS, res.actionId)
        assertEquals("Kembali", res.label)
    }

    @Test
    fun done_multiLine_isNewline() {
        val res = resolve(EditorInfo.IME_ACTION_DONE, multiLine, noEnter)
        assertEquals(EnterActionResolver.Mode.NEWLINE, res.mode)
        assertEquals("↵", res.label)
    }

    @Test
    fun unspecified_singleLine_sendsEnterKeyEvent_neverNewline() {
        // App search bars that declare no IME action and only handle
        // KEYCODE_ENTER: Enter must be delivered as a key event.
        for (action in listOf(EditorInfo.IME_ACTION_UNSPECIFIED, EditorInfo.IME_ACTION_NONE)) {
            val res = resolve(action)
            assertEquals(EnterActionResolver.Mode.ENTER_KEY_EVENT, res.mode)
            assertEquals(EnterActionResolver.Kind.ENTER_KEY_EVENT, res.kind)
            assertEquals("↵", res.label)
        }
    }

    @Test
    fun unspecified_multiLine_isNewline() {
        assertEquals(
            EnterActionResolver.Mode.NEWLINE,
            resolve(EditorInfo.IME_ACTION_UNSPECIFIED, multiLine).mode
        )
        assertEquals(
            EnterActionResolver.Mode.NEWLINE,
            resolve(EditorInfo.IME_ACTION_NONE, multiLine).mode
        )
    }

    @Test
    fun unknownAction_followsSingleVsMultiLine() {
        assertEquals(
            EnterActionResolver.Mode.ENTER_KEY_EVENT,
            resolve(99).mode
        )
        assertEquals(
            EnterActionResolver.Mode.NEWLINE,
            resolve(99, multiLine).mode
        )
    }

    @Test
    fun send_singleLineWithNoEnterFlag_degradesToKeyEvent() {
        val res = resolve(EditorInfo.IME_ACTION_SEND, imeFlags = noEnter)
        assertEquals(EnterActionResolver.Mode.ENTER_KEY_EVENT, res.mode)
    }

    @Test
    fun customLabelledAction_winsWithAppLabelAndId() {
        val res = resolve(
            EditorInfo.IME_ACTION_UNSPECIFIED,
            customActionId = 42,
            customLabel = "  Masuk  "
        )
        assertEquals(EnterActionResolver.Mode.EDITOR_ACTION, res.mode)
        assertEquals(EnterActionResolver.Kind.CUSTOM, res.kind)
        assertEquals(42, res.actionId)
        assertEquals("Masuk", res.label)
    }

    @Test
    fun customActionWithoutLabel_fallsBackToMaskedAction() {
        val res = resolve(
            EditorInfo.IME_ACTION_SEARCH,
            customActionId = 42,
            customLabel = "   "
        )
        assertEquals(EnterActionResolver.Kind.SEARCH, res.kind)
        assertEquals(EditorInfo.IME_ACTION_SEARCH, res.actionId)
    }

    @Test
    fun noEditorInfoDefaults_singleLineKeyEvent() {
        // resolve(0, TYPE_CLASS_TEXT): the service's null-EditorInfo default.
        val res = EnterActionResolver.resolve(0, InputType.TYPE_CLASS_TEXT)
        assertEquals(EnterActionResolver.Mode.ENTER_KEY_EVENT, res.mode)
    }
}
