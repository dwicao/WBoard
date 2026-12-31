package com.wboard.ime.ime

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.wboard.ime.R
import com.wboard.ime.clipboard.ClipboardHistoryStore
import com.wboard.ime.clipboard.ClipboardPanelView
import com.wboard.ime.prediction.IndonesianPredictionEngine
import com.wboard.ime.prediction.IndonesianPredictionEngine.Suggestion
import com.wboard.ime.prediction.UserBigramStore
import com.wboard.ime.prediction.UserLexiconStore
import com.wboard.ime.prediction.UserShortcutsStore
import com.wboard.ime.prefs.WBoardPrefs
import com.wboard.ime.bridge.WBoardRust
import com.wboard.ime.privacy.PrivacyGuard
import com.wboard.ime.ui.KeyboardTheme
import com.wboard.ime.ui.MainActivity
import com.wboard.ime.ui.SettingsActivity
import com.wboard.ime.voice.MicPermission
import com.wboard.ime.voice.WhisperModelManager
import com.wboard.ime.voice.WhisperVoiceController
import java.util.concurrent.Executors

class WBoardImeService : InputMethodService(),
    WBoardKeyboardView.Listener,
    SuggestionStripView.Listener,
    ClipboardPanelView.Listener,
    TextEditPanelView.Listener,
    WhisperVoiceController.Listener {

    private lateinit var prefs: WBoardPrefs
    private lateinit var userLexiconStore: UserLexiconStore
    private lateinit var userBigramStore: UserBigramStore
    private lateinit var userShortcutsStore: UserShortcutsStore
    private lateinit var predictionEngine: IndonesianPredictionEngine
    private lateinit var voiceController: WhisperVoiceController
    private var clipboardManager: ClipboardManager? = null
    private val clipboardStore = ClipboardHistoryStore()

    private var rootContainer: LinearLayout? = null
    private var keyboardStack: FrameLayout? = null
    private var suggestionStrip: SuggestionStripView? = null
    private var keyboardView: WBoardKeyboardView? = null
    private var clipboardPanel: ClipboardPanelView? = null
    private var textEditPanel: TextEditPanelView? = null
    private var isClipboardOpen: Boolean = false
    private var isTextEditOpen: Boolean = false
    private var isTextSelecting: Boolean = false
    private var incognitoOverride: Boolean = false
    private var lastDeletedChunk: String? = null
    private var freshSmartChip: Triple<String, String, Long>? = null
    private var userShortcuts: Map<String, String> = emptyMap()
    private var lastSeenShortcutsAt: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var currentTheme: KeyboardTheme = KeyboardTheme.LIGHT
    private var fieldPolicy = PrivacyGuard.evaluate(null)
    private var currentMode: KeyboardMode = KeyboardMode.ALPHA
    private var shiftState: ShiftState = ShiftState.OFF

    private val composingWord = StringBuilder()
    private var previousWord: String? = null
    private var previousPreviousWord: String? = null
    private var lastAutoCorrected: Pair<String, String>? = null
    private var lastAutoCommitCandidate: String? = null
    private var lastSelStart: Int = -1
    private var lastSelEnd: Int = -1
    private var lastShiftTapTime: Long = 0L
    private var lastSpaceTapTime: Long = 0L
    private var voiceIsOnDevice: Boolean = false

    // Learned-word live-sync state (see syncLearnState).
    @Volatile
    private var engineReady: Boolean = false
    private var learnWordsLoaded: Boolean = false
    private var lastSeenClearedAt: Long = 0L
    private var currentPackage: String? = null
    private var activeHeightScale: Float? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        mainHandler.post { applyPreferencesAndTheme() }
    }

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureCurrentSystemClip()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = WBoardPrefs(this)
        prefs.registerListener(prefListener)
        lastSeenClearedAt = prefs.learnedClearedAt
        userLexiconStore = UserLexiconStore(this)
        userBigramStore = UserBigramStore(this)
        userShortcutsStore = UserShortcutsStore(this)
        userShortcuts = userShortcutsStore.load()
        lastSeenShortcutsAt = prefs.shortcutsUpdatedAt
        predictionEngine = IndonesianPredictionEngine()
        voiceController = WhisperVoiceController(this, this)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipChangedListener)
        captureCurrentSystemClip()

        bgExecutor.execute {
            runCatching {
                assets.open("dict/id_unigrams.tsv").use { unigrams ->
                    assets.open("dict/id_bigrams.tsv").use { bigrams ->
                        assets.open("dict/id_shorthands.tsv").use { shorthands ->
                            assets.open("dict/id_trigrams.tsv").use { trigrams ->
                                predictionEngine.loadFromStreams(unigrams, bigrams, shorthands, trigrams)
                            }
                        }
                    }
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to load dictionary assets", err)
            }
            if (prefs.learnWordsLocally) {
                runCatching {
                    predictionEngine.setUserWords(userLexiconStore.load())
                    predictionEngine.setUserWordPairs(userBigramStore.load())
                }.onSuccess {
                    learnWordsLoaded = true
                }.onFailure { err ->
                    Log.e(TAG, "Failed to load local user lexicon", err)
                }
            }
            engineReady = true
            mainHandler.post { refreshSuggestions() }
        }
    }

    override fun onCreateInputView(): View {
        val strip = SuggestionStripView(this).apply {
            listener = this@WBoardImeService
        }
        val kb = WBoardKeyboardView(this).apply {
            listener = this@WBoardImeService
        }
        val clipPanel = ClipboardPanelView(this).apply {
            listener = this@WBoardImeService
            visibility = View.GONE
        }
        val editPanel = TextEditPanelView(this).apply {
            listener = this@WBoardImeService
            visibility = View.GONE
        }
        val stack = FrameLayout(this).apply {
            addView(
                kb,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                clipPanel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                editPanel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                strip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                stack,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val navBar = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.setPadding(0, 0, 0, navBar.bottom)
            insets
        }

        suggestionStrip = strip
        keyboardView = kb
        clipboardPanel = clipPanel
        textEditPanel = editPanel
        rootContainer = container
        keyboardStack = stack
        applyPreferencesAndTheme()
        return container
    }

    override fun onStartInputView(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(attribute, restarting)
        fieldPolicy = PrivacyGuard.evaluate(attribute)
        currentPackage = attribute?.packageName
        activeHeightScale = currentPackage?.let { prefs.heightScaleForPackage(it) }
        composingWord.setLength(0)
        lastAutoCorrected = null
        lastAutoCommitCandidate = null
        lastSelStart = attribute?.initialSelStart ?: -1
        lastSelEnd = attribute?.initialSelEnd ?: -1
        lastDeletedChunk = null
        isTextSelecting = false
        setClipboardOpen(false)
        setTextEditOpen(false)

        currentMode = if (fieldPolicy.preferNumericLayout) {
            KeyboardMode.NUMERIC
        } else {
            KeyboardMode.ALPHA
        }

        extractPreviousWordFromCursor()
        updateAutoCapitalization()
        applyPreferencesAndTheme()
        refreshSuggestions()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (voiceController.isActive()) {
            voiceController.cancel()
        }
        finishComposingOnce()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd
        )
        lastSelStart = newSelStart
        lastSelEnd = newSelEnd
        if (composingWord.isNotEmpty() && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            composingWord.setLength(0)
            lastAutoCommitCandidate = null
            if (candidatesStart >= 0 && candidatesEnd >= 0) {
                currentInputConnection?.finishComposingText()
            }
            extractPreviousWordFromCursor()
            refreshSuggestions()
        } else if (composingWord.isEmpty() && !voiceController.isActive()) {
            extractPreviousWordFromCursor()
            updateAutoCapitalization()
            refreshKeyboardView()
            refreshSuggestions()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // System day/night flipped while the keyboard is visible: an AUTO
        // theme must re-resolve immediately (including IME window and
        // navigation-bar colors) instead of leaving the bottom of the
        // keyboard painted with the previous mode's colors.
        applyPreferencesAndTheme()
    }

    override fun onDestroy() {
        prefs.unregisterListener(prefListener)
        clipboardManager?.removePrimaryClipChangedListener(clipChangedListener)
        clipboardStore.clear()
        clipboardStore.close()
        voiceController.destroy()
        bgExecutor.shutdownNow()
        predictionEngine.close()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Keep the Whisper model warm across normal app switches; only release
        // it under real memory pressure (foreground critical or deep background).
        if (level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_MODERATE) {
            voiceController.unloadModel()
        }
    }

    // --- WBoardKeyboardView.Listener ---

    override fun onKeyInput(code: Int, text: String?) {
        val ic = currentInputConnection ?: return
        if (voiceController.isActive()) {
            voiceController.cancel()
        }

        when (code) {
            KeyCode.SHIFT -> handleShiftTap()
            KeyCode.BACKSPACE -> handleBackspace(ic)
            KeyCode.SPACE -> handleSpace(ic)
            KeyCode.ENTER -> handleEnter(ic)
            KeyCode.MODE_SYMBOLS -> {
                if (composingWord.isNotEmpty()) commitComposingRaw()
                currentMode = KeyboardMode.SYMBOLS
                refreshKeyboardView()
            }
            KeyCode.MODE_MORE_SYMBOLS -> {
                if (composingWord.isNotEmpty()) commitComposingRaw()
                currentMode = KeyboardMode.MORE_SYMBOLS
                refreshKeyboardView()
            }
            KeyCode.MODE_EMOJI -> {
                if (composingWord.isNotEmpty()) commitComposingRaw()
                currentMode = KeyboardMode.EMOJI
                refreshKeyboardView()
            }
            KeyCode.MODE_ALPHA -> {
                currentMode = KeyboardMode.ALPHA
                refreshKeyboardView()
            }
            else -> {
                val str = text ?: return
                handleTextInput(ic, str)
            }
        }
    }

    override fun onKeyHoldAction(action: HoldAction) {
        when (action) {
            HoldAction.CLIPBOARD -> toggleClipboardPanel()
            HoldAction.VOICE -> onVoiceClicked()
            HoldAction.SETTINGS -> openSettings()
            HoldAction.NONE -> Unit
        }
    }

    override fun onDeleteWord() {
        val ic = currentInputConnection ?: return
        lastAutoCorrected = null
        if (composingWord.isNotEmpty()) {
            val deleted = composingWord.toString()
            lastDeletedChunk = deleted + (lastDeletedChunk ?: "")
            composingWord.setLength(0)
            ic.setComposingText("", 1)
            ic.finishComposingText()
            extractPreviousWordFromCursor()
            updateAutoCapitalization()
            refreshKeyboardView()
            refreshSuggestions()
            return
        }
        val before = ic.getTextBeforeCursor(40, 0)?.toString().orEmpty()
        if (before.isEmpty()) return
        var idx = before.length
        while (idx > 0 && before[idx - 1].isWhitespace()) idx--
        while (idx > 0 && !before[idx - 1].isWhitespace()) idx--
        val deleteCount = before.length - idx
        if (deleteCount > 0) {
            val deleted = before.substring(idx)
            lastDeletedChunk = (deleted + (lastDeletedChunk ?: "")).take(64)
            ic.deleteSurroundingText(deleteCount, 0)
        }
        extractPreviousWordFromCursor()
        updateAutoCapitalization()
        refreshKeyboardView()
        refreshSuggestions()
    }

    override fun onMoveCursor(deltaChars: Int) {
        val ic = currentInputConnection ?: return
        commitComposingRaw()
        val keyCode = if (deltaChars < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        val steps = kotlin.math.abs(deltaChars).coerceAtMost(8)
        for (i in 0 until steps) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    // --- SuggestionStripView.Listener ---

    override fun onSuggestionClicked(suggestion: Suggestion) {
        val ic = currentInputConnection ?: return
        if (suggestion.isActionChip) {
            val payload = suggestion.commitTextOverride ?: suggestion.text
            when (suggestion.actionKind) {
                "undo_delete" -> {
                    ic.commitText(payload, 1)
                    lastDeletedChunk = null
                    extractPreviousWordFromCursor()
                }
                "smart_paste" -> {
                    ic.commitText(payload, 1)
                    freshSmartChip = null
                    lastDeletedChunk = null
                    extractPreviousWordFromCursor()
                }
                "shortcut" -> {
                    ic.commitText(if (suggestion.appendSpace) "$payload " else payload, 1)
                    composingWord.setLength(0)
                    lastAutoCommitCandidate = null
                    lastDeletedChunk = null
                    extractPreviousWordFromCursor()
                }
                "emoji" -> {
                    commitComposingRaw()
                    ic.commitText(payload, 1)
                    prefs.recordRecentEmoji(payload)
                    keyboardView?.setRecentEmojis(prefs.getRecentEmojis())
                    lastDeletedChunk = null
                }
                else -> ic.commitText(payload, 1)
            }
            lastAutoCorrected = null
            updateAutoCapitalization()
            refreshKeyboardView()
            refreshSuggestions()
            return
        }
        lastDeletedChunk = null
        if (composingWord.isNotEmpty()) {
            val original = composingWord.toString()
            ic.commitText("${suggestion.text} ", 1)
            if (suggestion.text != original) {
                lastAutoCorrected = original to suggestion.text
            } else {
                lastAutoCorrected = null
            }
            composingWord.setLength(0)
            lastAutoCommitCandidate = null
        } else {
            ic.commitText("${suggestion.text} ", 1)
            lastAutoCorrected = null
        }
        setPreviousWord(suggestion.text.lowercase())
        maybeLearnWord(suggestion.text)
        updateAutoCapitalization()
        refreshKeyboardView()
        refreshSuggestions()
    }

    private fun toggleClipboardPanel() {
        if (!prefs.clipboardEnabled || fieldPolicy.isPasswordOrSensitive) return
        if (voiceController.isActive()) {
            voiceController.cancel()
        }
        captureCurrentSystemClip()
        setClipboardOpen(!isClipboardOpen)
    }

    override fun onVoiceClicked() {
        if (!fieldPolicy.allowVoiceInput || !prefs.voiceInputEnabled) return
        setClipboardOpen(false)
        if (voiceController.isActive()) {
            voiceController.stopAndTranscribe()
            return
        }
        if (!MicPermission.hasAudioPermission(this)) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_REQUEST_MIC, true)
            }
            startActivity(intent)
            return
        }
        if (WhisperModelManager.activeModelFile(this, prefs.whisperModelId) == null) {
            onVoiceError("no_model")
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_SETUP_VOICE_MODEL, true)
            }
            startActivity(intent)
            return
        }
        commitComposingRaw()
        val before = currentInputConnection?.getTextBeforeCursor(16, 0)?.toString().orEmpty()
        val capFirst = before.isBlank() || isSentenceBoundaryChar(before.trimEnd().lastOrNull())
        voiceController.startListening(
            preferredModelId = prefs.whisperModelId,
            applyPunctuation = prefs.voicePunctuationEnabled,
            capitalizeFirst = capFirst
        )
    }

    override fun onVoiceCancelClicked() {
        voiceController.cancel()
        currentInputConnection?.setComposingText("", 1)
        currentInputConnection?.finishComposingText()
    }

    // --- ClipboardPanelView.Listener ---

    override fun onClipSelected(text: String) {
        val ic = currentInputConnection ?: return
        commitComposingRaw()
        ic.commitText(text, 1)
        // Panel stays open so several clips can be pasted in a row;
        // the user closes it explicitly (ABC / long-press ?123).
        extractPreviousWordFromCursor()
        updateAutoCapitalization()
        refreshKeyboardView()
        refreshSuggestions()
    }

    override fun onClipDelete(text: String) {
        clipboardStore.remove(text)
        clipboardPanel?.setClips(clipboardStore.itemsDetailed())
    }

    override fun onClipPinToggle(text: String) {
        clipboardStore.togglePin(text)
        clipboardPanel?.setClips(clipboardStore.itemsDetailed())
    }

    override fun onStripHeightDrag(deltaYPx: Float) {
        val current = activeHeightScale ?: prefs.heightPreset.scale
        val updated = (current - deltaYPx * 0.0015f).coerceIn(0.75f, 1.35f)
        if (updated == activeHeightScale) return
        activeHeightScale = updated
        currentPackage?.let { prefs.setHeightScaleForPackage(it, updated) }
        refreshKeyboardView()
    }

    override fun onClipboardClearAll() {
        clipboardStore.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { clipboardManager?.clearPrimaryClip() }
        }
        clipboardPanel?.setClips(emptyList())
    }

    override fun onClipboardClose() {
        setClipboardOpen(false)
    }

    override fun onOpenTextEdit() {
        setClipboardOpen(false)
        setTextEditOpen(true)
    }

    override fun onToggleIncognito() {
        incognitoOverride = !incognitoOverride
        clipboardPanel?.setIncognitoState(incognitoOverride)
        suggestionStrip?.setPolicyState(
            passwordMode = fieldPolicy.isPasswordOrSensitive,
            incognitoMode = incognitoOverride
        )
        refreshSuggestions()
    }

    override fun onTextEditAction(action: TextEditPanelView.Action) {
        val ic = currentInputConnection ?: return
        val meta = if (isTextSelecting) KeyEvent.META_SHIFT_ON else 0
        fun sendNav(keyCode: Int) {
            ic.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            ic.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, meta))
        }
        when (action) {
            TextEditPanelView.Action.LEFT -> sendNav(KeyEvent.KEYCODE_DPAD_LEFT)
            TextEditPanelView.Action.RIGHT -> sendNav(KeyEvent.KEYCODE_DPAD_RIGHT)
            TextEditPanelView.Action.UP -> sendNav(KeyEvent.KEYCODE_DPAD_UP)
            TextEditPanelView.Action.DOWN -> sendNav(KeyEvent.KEYCODE_DPAD_DOWN)
            TextEditPanelView.Action.HOME -> sendNav(KeyEvent.KEYCODE_MOVE_HOME)
            TextEditPanelView.Action.END -> sendNav(KeyEvent.KEYCODE_MOVE_END)
            TextEditPanelView.Action.TOGGLE_SELECT -> {
                isTextSelecting = !isTextSelecting
                textEditPanel?.setSelecting(isTextSelecting)
            }
            TextEditPanelView.Action.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
            TextEditPanelView.Action.COPY -> ic.performContextMenuAction(android.R.id.copy)
            TextEditPanelView.Action.CUT -> ic.performContextMenuAction(android.R.id.cut)
            TextEditPanelView.Action.PASTE -> ic.performContextMenuAction(android.R.id.paste)
            TextEditPanelView.Action.CLOSE -> {
                isTextSelecting = false
                setTextEditOpen(false)
            }
        }
    }

    private fun setTextEditOpen(open: Boolean) {
        isTextEditOpen = open
        if (isTextEditOpen) {
            commitComposingRaw()
            val h = keyboardView?.currentTargetHeightPx() ?: 0
            textEditPanel?.apply {
                setTargetHeightPx(h)
                setSelecting(isTextSelecting)
                applyTheme(currentTheme)
                visibility = View.VISIBLE
            }
            clipboardPanel?.visibility = View.GONE
            keyboardView?.visibility = View.GONE
        } else {
            textEditPanel?.visibility = View.GONE
            if (!isClipboardOpen) {
                keyboardView?.visibility = View.VISIBLE
            }
        }
    }

    private fun setClipboardOpen(open: Boolean) {
        isClipboardOpen = open && prefs.clipboardEnabled && !fieldPolicy.isPasswordOrSensitive
        if (isClipboardOpen) {
            val h = keyboardView?.currentTargetHeightPx() ?: 0
            clipboardPanel?.apply {
                setTargetHeightPx(h)
                setIncognitoState(incognitoOverride)
                applyTheme(currentTheme)
                setClips(currentClipboardDisplayList())
                visibility = View.VISIBLE
            }
            textEditPanel?.visibility = View.GONE
            isTextEditOpen = false
            keyboardView?.visibility = View.GONE
        } else {
            clipboardPanel?.visibility = View.GONE
            if (!isTextEditOpen) {
                keyboardView?.visibility = View.VISIBLE
            }
        }
    }

    private fun captureCurrentSystemClip() {
        val cm = clipboardManager ?: return
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return
        val desc = clip.description
        val isSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            false
        }
        if (isSensitive || clip.itemCount == 0) return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        if (WBoardRust.available) {
            val packed = runCatching { WBoardRust.nativeExtractSmartChip(text) }.getOrDefault("")
            if (packed.isNotEmpty()) {
                val sepIdx = packed.indexOf(WBoardRust.SEP)
                if (sepIdx > 0 && sepIdx + 1 < packed.length) {
                    freshSmartChip = Triple(
                        packed.substring(0, sepIdx),
                        packed.substring(sepIdx + 1),
                        System.currentTimeMillis()
                    )
                }
            }
        }
        if (prefs.clipboardHistoryEnabled && !incognitoOverride) {
            clipboardStore.recordClip(text, isSensitive = false)
        }
        if (isClipboardOpen) {
            clipboardPanel?.setClips(currentClipboardDisplayList())
        }
        mainHandler.post { refreshSuggestions() }
    }

    private fun currentClipboardDisplayList(): List<ClipboardHistoryStore.Item> {
        if (prefs.clipboardHistoryEnabled) {
            return clipboardStore.itemsDetailed()
        }
        val cm = clipboardManager ?: return emptyList()
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return emptyList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        ) {
            return emptyList()
        }
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { it.isNotBlank() }
        return if (text != null) {
            listOf(ClipboardHistoryStore.Item(text, isPinned = false))
        } else {
            emptyList()
        }
    }

    private fun openSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    // --- WhisperVoiceController.Listener ---

    override fun onVoiceListeningStarted() {
        suggestionStrip?.setVoiceState(
            active = true,
            onDevice = true,
            partialText = "",
            statusText = ""
        )
    }

    override fun onVoiceRmsChanged(level: Float) {
        suggestionStrip?.updateVoiceRms(level)
    }

    override fun onVoiceTranscribing() {
        suggestionStrip?.setVoiceState(
            active = true,
            onDevice = true,
            partialText = getString(R.string.ime_voice_transcribing)
        )
    }

    override fun onVoiceFinalResult(text: String) {
        val ic = currentInputConnection
        if (ic != null) {
            val needsSpace = !text.endsWith("\n") && !text.endsWith(" ")
            val toCommit = if (needsSpace) "$text " else text
            ic.commitText(toCommit, 1)
        }
        suggestionStrip?.setVoiceState(active = false)
        extractPreviousWordFromCursor()
        updateAutoCapitalization()
        refreshKeyboardView()
        refreshSuggestions()
    }

    override fun onVoiceError(reason: String) {
        val message = when (reason) {
            "no_permission" -> getString(R.string.ime_voice_no_permission)
            "no_model" -> getString(R.string.ime_voice_no_model)
            else -> getString(R.string.ime_voice_error, reason)
        }
        suggestionStrip?.setVoiceState(active = false, statusText = message)
        mainHandler.postDelayed({
            if (!voiceController.isActive()) {
                suggestionStrip?.setVoiceState(active = false, statusText = "")
                refreshSuggestions()
            }
        }, 3000L)
    }

    override fun onVoiceStopped() {
        suggestionStrip?.setVoiceState(active = false)
        refreshSuggestions()
    }

    // --- Input Handling Helpers ---

    private fun handleTextInput(ic: InputConnection, str: String) {
        lastAutoCorrected = null
        lastDeletedChunk = null
        val ch = str[0]
        if (currentMode == KeyboardMode.EMOJI) {
            commitComposingRaw()
            ic.commitText(str, 1)
            prefs.recordRecentEmoji(str)
            keyboardView?.setRecentEmojis(prefs.getRecentEmojis())
            refreshSuggestions()
            return
        }
        val isWordChar = ch.isLetter() && canComposePredictions()

        if (isWordChar) {
            if (composingWord.isEmpty()) {
                val snapshot = snapshotCursorContext(ic)
                val beforeWasFull = snapshot != null && snapshot.before.length >= MAX_RECOMPOSE_CHARS
                val wordIdx = if (snapshot != null &&
                    snapshot.absSelStart >= 0 &&
                    snapshot.absSelStart == snapshot.absSelEnd &&
                    isCursorAtWordEnd(snapshot.after)
                ) {
                    trailingWordStartForRecompose(snapshot.before, beforeWasFull)
                } else {
                    null
                }
                if (snapshot != null && wordIdx != null) {
                    val wordLen = snapshot.before.length - wordIdx
                    if (snapshot.absSelStart >= wordLen) {
                        ic.beginBatchEdit()
                        try {
                            tryAttachComposingRegion(
                                ic,
                                snapshot.before,
                                wordIdx,
                                snapshot.absSelStart
                            )
                            composingWord.append(str)
                            ic.setComposingText(composingWord.toString(), 1)
                        } finally {
                            ic.endBatchEdit()
                        }
                        lastSelStart = snapshot.absSelStart + str.length
                        lastSelEnd = lastSelStart
                    } else {
                        composingWord.append(str)
                        ic.setComposingText(composingWord.toString(), 1)
                        if (lastSelStart >= 0) {
                            lastSelStart += str.length
                            lastSelEnd = lastSelStart
                        }
                    }
                } else {
                    composingWord.append(str)
                    ic.setComposingText(composingWord.toString(), 1)
                    if (snapshot != null && snapshot.absSelStart >= 0) {
                        lastSelStart = minOf(snapshot.absSelStart, snapshot.absSelEnd) + str.length
                        lastSelEnd = lastSelStart
                    }
                }
            } else {
                composingWord.append(str)
                ic.setComposingText(composingWord.toString(), 1)
                if (lastSelStart >= 0) {
                    lastSelStart += str.length
                    lastSelEnd = lastSelStart
                }
            }
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                refreshKeyboardView()
            }
            refreshSuggestions()
        } else {
            commitComposingRaw()
            // Auto-clean a single trailing space before punctuation (e.g. after tapping a suggestion).
            if (str.length == 1 && ch in ",.!?:;") {
                val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
                if (before.length >= 2 && before.endsWith(" ")) {
                    val prevChar = before[before.length - 2]
                    if (prevChar.isLetterOrDigit() || prevChar == ')' || prevChar == '"' || prevChar == '\'') {
                        ic.deleteSurroundingText(1, 0)
                    }
                }
            }
            ic.commitText(str, 1)
            if (lastSelStart >= 0 && lastSelEnd >= 0) {
                lastSelStart = minOf(lastSelStart, lastSelEnd) + str.length
                lastSelEnd = lastSelStart
            }
            if (ch == '.' || ch == '?' || ch == '!') {
                setPreviousWord(null)
            }
            if (shiftState == ShiftState.ONCE && !ch.isWhitespace()) {
                shiftState = ShiftState.OFF
            } else {
                updateAutoCapitalization()
            }
            refreshKeyboardView()
            refreshSuggestions()
        }
    }

    private fun handleSpace(ic: InputConnection) {
        val now = System.currentTimeMillis()
        if (composingWord.isNotEmpty()) {
            val typed = composingWord.toString()
            val chosen = if (fieldPolicy.allowAutocorrect &&
                prefs.autocorrectEnabled &&
                lastAutoCommitCandidate != null
            ) {
                lastAutoCommitCandidate!!
            } else {
                typed
            }
            ic.commitText("$chosen ", 1)
            lastAutoCorrected = if (chosen != typed) typed to chosen else null
            composingWord.setLength(0)
            lastAutoCommitCandidate = null
            setPreviousWord(chosen.lowercase())
            maybeLearnWord(chosen)
            lastSpaceTapTime = now
            updateAutoCapitalization()
            refreshKeyboardView()
            refreshSuggestions()
            return
        }

        // Double-space period shortcut
        if (prefs.doubleSpacePeriodEnabled &&
            !fieldPolicy.isPasswordOrSensitive &&
            now - lastSpaceTapTime <= DOUBLE_TAP_WINDOW_MS
        ) {
            val before = ic.getTextBeforeCursor(3, 0)?.toString().orEmpty()
            if (before.length >= 2 && before.endsWith(" ") && before[before.length - 2].isLetterOrDigit()) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpaceTapTime = 0L
                setPreviousWord(null)
                updateAutoCapitalization()
                refreshKeyboardView()
                refreshSuggestions()
                return
            }
        }

        lastSpaceTapTime = now
        lastAutoCorrected = null
        ic.commitText(" ", 1)
        extractPreviousWordFromCursor()
        updateAutoCapitalization()
        refreshKeyboardView()
        refreshSuggestions()
    }

    private fun handleBackspace(ic: InputConnection) {
        // Immediate undo of auto-correction
        val undo = lastAutoCorrected
        if (undo != null && composingWord.isEmpty()) {
            val expectedSuffix = "${undo.second} "
            val before = ic.getTextBeforeCursor(expectedSuffix.length, 0)?.toString().orEmpty()
            if (before == expectedSuffix) {
                ic.deleteSurroundingText(expectedSuffix.length, 0)
                composingWord.append(undo.first)
                ic.setComposingText(undo.first, 1)
                lastAutoCorrected = null
                refreshSuggestions()
                return
            }
        }
        lastAutoCorrected = null

        if (composingWord.isNotEmpty()) {
            val cp = Character.codePointBefore(composingWord, composingWord.length)
            val charCount = Character.charCount(cp)
            composingWord.delete(composingWord.length - charCount, composingWord.length)
            ic.setComposingText(composingWord.toString(), 1)
            if (lastSelStart >= charCount) {
                lastSelStart -= charCount
                lastSelEnd = lastSelStart
            }
            if (composingWord.isEmpty()) {
                ic.finishComposingText()
                extractPreviousWordFromCursor()
                updateAutoCapitalization()
                refreshKeyboardView()
            }
            refreshSuggestions()
            return
        }

        val selected = ic.getSelectedText(0)
        val hasSelection = !selected.isNullOrEmpty()
        val snapshot = if (canComposePredictions()) snapshotCursorContext(ic) else null
        if (snapshot == null) {
            if (hasSelection) {
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingText(1, 0)
            }
            extractPreviousWordFromCursor()
            updateAutoCapitalization()
            refreshKeyboardView()
            refreshSuggestions()
            return
        }

        val beforeWasFull = snapshot.before.length >= MAX_RECOMPOSE_CHARS
        val remaining: String
        val newCursorAbs: Int
        var attached = false

        ic.beginBatchEdit()
        try {
            if (hasSelection) {
                ic.commitText("", 1)
                remaining = snapshot.before
                newCursorAbs = if (
                    snapshot.absSelStart >= 0 &&
                    snapshot.absSelEnd >= 0 &&
                    snapshot.absSelStart != snapshot.absSelEnd
                ) {
                    minOf(snapshot.absSelStart, snapshot.absSelEnd)
                } else {
                    -1
                }
            } else {
                val deleteCount = if (snapshot.before.isNotEmpty()) {
                    Character.charCount(
                        Character.codePointBefore(snapshot.before, snapshot.before.length)
                    )
                } else {
                    1
                }
                ic.deleteSurroundingText(deleteCount, 0)
                remaining = if (snapshot.before.length >= deleteCount) {
                    snapshot.before.substring(0, snapshot.before.length - deleteCount)
                } else {
                    ""
                }
                newCursorAbs = if (snapshot.absSelStart >= deleteCount) {
                    snapshot.absSelStart - deleteCount
                } else {
                    -1
                }
            }

            if (newCursorAbs >= 0 && isCursorAtWordEnd(snapshot.after)) {
                val wordIdx = trailingWordStartForRecompose(remaining, beforeWasFull)
                if (wordIdx != null) {
                    attached = tryAttachComposingRegion(ic, remaining, wordIdx, newCursorAbs)
                }
            }
        } finally {
            ic.endBatchEdit()
        }

        if (!attached) {
            if (newCursorAbs >= 0) {
                lastSelStart = newCursorAbs
                lastSelEnd = newCursorAbs
            }
            extractPreviousWordFromCursor()
            updateAutoCapitalization()
            refreshKeyboardView()
        }
        refreshSuggestions()
    }

    private fun handleEnter(ic: InputConnection) {
        // Commit the composing word verbatim first (never autocorrected:
        // searches/URLs/message sends must use exactly what was typed).
        commitComposingRaw()
        val info = currentInputEditorInfo
        val resolved = EnterActionResolver.resolve(
            imeOptions = info?.imeOptions ?: 0,
            inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT,
            customActionId = info?.actionId ?: 0,
            customActionLabel = info?.actionLabel?.toString()
        )

        when (resolved.mode) {
            EnterActionResolver.Mode.EDITOR_ACTION -> {
                // Field asked for a real action (search/go/send/next/...).
                // If the app declines it, fall back to a KEYCODE_ENTER key
                // event for apps that only listen to key events; a newline
                // is never inserted here.
                if (!ic.performEditorAction(resolved.actionId)) {
                    sendEnterKeyEvent(ic)
                }
                setPreviousWord(null)
            }
            EnterActionResolver.Mode.ENTER_KEY_EVENT -> {
                // Single-line field with no declared action (common in
                // app search bars): let the editor/app handle Enter itself.
                sendEnterKeyEvent(ic)
            }
            EnterActionResolver.Mode.NEWLINE -> {
                ic.commitText("\n", 1)
                setPreviousWord(null)
                updateAutoCapitalization()
                refreshKeyboardView()
            }
        }
        refreshSuggestions()
    }

    private fun sendEnterKeyEvent(ic: InputConnection) {
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }

    private fun handleShiftTap() {
        val ic = currentInputConnection
        if (ic != null) {
            val selected = ic.getSelectedText(0)?.toString()
            if (!selected.isNullOrEmpty() && selected.any { it.isLetter() }) {
                val transformed = cycleSelectionCase(selected)
                val snap = snapshotCursorContext(ic)
                val selStart = if (snap != null && snap.absSelStart >= 0 && snap.absSelEnd >= 0) {
                    minOf(snap.absSelStart, snap.absSelEnd)
                } else {
                    -1
                }
                ic.beginBatchEdit()
                try {
                    ic.commitText(transformed, 1)
                    if (selStart >= 0) {
                        ic.setSelection(selStart, selStart + transformed.length)
                    }
                } finally {
                    ic.endBatchEdit()
                }
                return
            }
        }
        val now = System.currentTimeMillis()
        shiftState = when (shiftState) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> {
                if (now - lastShiftTapTime <= DOUBLE_TAP_WINDOW_MS) {
                    ShiftState.CAPS_LOCK
                } else {
                    ShiftState.OFF
                }
            }
            ShiftState.CAPS_LOCK -> ShiftState.OFF
        }
        lastShiftTapTime = now
        refreshKeyboardView()
    }

    private fun cycleSelectionCase(text: String): String {
        val letters = text.filter { it.isLetter() }
        val allUpper = letters.isNotEmpty() && letters.all { it.isUpperCase() }
        val allLower = letters.isNotEmpty() && letters.all { it.isLowerCase() }
        return when {
            allUpper -> text.lowercase()
            allLower -> {
                val sb = StringBuilder(text.length)
                var capNext = true
                for (c in text) {
                    if (capNext && c.isLetter()) {
                        sb.append(c.uppercaseChar())
                        capNext = false
                    } else {
                        sb.append(c.lowercaseChar())
                        if (c.isWhitespace()) capNext = true
                    }
                }
                sb.toString()
            }
            else -> text.uppercase()
        }
    }

    /**
     * Hide-time composing settlement. By the time the input view
     * finishes, most editors have already finished the composing
     * region (the text is committed plain text), so commitText(word)
     * here would insert a second copy ("hallohallo") on every hide.
     * finishComposingText commits an active region exactly once and
     * is a harmless no-op when the region was already finished —
     * either way the word lands exactly once.
     */
    private fun finishComposingOnce() {
        if (composingWord.isNotEmpty()) {
            val word = composingWord.toString()
            currentInputConnection?.finishComposingText()
            setPreviousWord(word.lowercase())
            composingWord.setLength(0)
            lastAutoCommitCandidate = null
        }
    }

    private fun commitComposingRaw() {
        if (composingWord.isNotEmpty()) {
            val word = composingWord.toString()
            currentInputConnection?.commitText(word, 1)
            setPreviousWord(word.lowercase())
            composingWord.setLength(0)
            lastAutoCommitCandidate = null
        }
    }

    /** Shifts the two-word context: current previous becomes previous-previous. */
    private fun setPreviousWord(word: String?) {
        previousPreviousWord = previousWord
        previousWord = word
    }

    private data class CursorSnapshot(
        val before: String,
        val after: String,
        val absSelStart: Int,
        val absSelEnd: Int
    )

    private fun canComposePredictions(): Boolean =
        !fieldPolicy.isPasswordOrSensitive && fieldPolicy.allowPredictions && prefs.predictionsEnabled

    private fun isCursorAtWordEnd(after: String): Boolean =
        after.isEmpty() || !after[0].isLetter()

    private fun snapshotCursorContext(ic: InputConnection): CursorSnapshot? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val st = ic.getSurroundingText(MAX_RECOMPOSE_CHARS, 1, 0)
            if (st != null && st.offset >= 0 && st.selectionStart >= 0 && st.selectionEnd >= 0) {
                val text = st.text.toString()
                val relStart = st.selectionStart.coerceIn(0, text.length)
                val relEnd = st.selectionEnd.coerceIn(0, text.length)
                val minRel = minOf(relStart, relEnd)
                val maxRel = maxOf(relStart, relEnd)
                return CursorSnapshot(
                    before = text.substring(0, minRel),
                    after = text.substring(maxRel),
                    absSelStart = st.offset + relStart,
                    absSelEnd = st.offset + relEnd
                )
            }
        }
        val before = ic.getTextBeforeCursor(MAX_RECOMPOSE_CHARS, 0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(1, 0)?.toString().orEmpty()
        var selStart = lastSelStart
        var selEnd = lastSelEnd
        if (selStart < 0 || selEnd < 0 || before.length > minOf(selStart, selEnd)) {
            val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
            if (extracted != null && extracted.selectionStart >= 0 && extracted.selectionEnd >= 0) {
                selStart = extracted.selectionStart
                selEnd = extracted.selectionEnd
            }
        }
        return CursorSnapshot(
            before = before,
            after = after,
            absSelStart = selStart,
            absSelEnd = selEnd
        )
    }

    private fun trailingWordStartForRecompose(remaining: String, beforeWasFull: Boolean): Int? {
        if (remaining.isEmpty()) return null
        var idx = remaining.length
        while (idx > 0 && remaining[idx - 1].isLetter()) idx--
        if (idx == remaining.length) return null
        if (beforeWasFull && idx == 0) return null
        if (idx > 0) {
            val boundary = remaining[idx - 1]
            if (boundary.isLetterOrDigit() ||
                boundary == '_' ||
                boundary == '@' ||
                boundary == '#' ||
                boundary == '/' ||
                boundary == '.'
            ) {
                return null
            }
        }
        return idx
    }

    private fun tryAttachComposingRegion(
        ic: InputConnection,
        remaining: String,
        wordStartIdx: Int,
        cursorAbs: Int
    ): Boolean {
        val word = remaining.substring(wordStartIdx)
        val regionStart = cursorAbs - word.length
        if (word.isEmpty() || regionStart < 0) return false
        if (!ic.setComposingRegion(regionStart, cursorAbs)) return false
        composingWord.setLength(0)
        composingWord.append(word)
        lastSelStart = cursorAbs
        lastSelEnd = cursorAbs
        applyPreviousContextFrom(remaining.substring(0, wordStartIdx))
        return true
    }

    private fun extractPreviousWordFromCursor() {
        val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString().orEmpty()
        applyPreviousContextFrom(before)
    }

    private fun applyPreviousContextFrom(before: String) {
        val trimmed = before.trimEnd()
        if (trimmed.isEmpty() ||
            isSentenceBoundaryChar(before.lastOrNull(), includeNewline = true) ||
            isSentenceBoundaryChar(trimmed.lastOrNull(), includeNewline = true)
        ) {
            previousWord = null
            previousPreviousWord = null
            return
        }
        val lastSep = maxOf(trimmed.lastIndexOf(' '), trimmed.lastIndexOf('\n'))
        val lastToken = if (lastSep >= 0) trimmed.substring(lastSep + 1) else trimmed
        val beforeLast = if (lastSep >= 0) trimmed.substring(0, lastSep).trimEnd() else ""
        val prev2Sep = maxOf(beforeLast.lastIndexOf(' '), beforeLast.lastIndexOf('\n'))
        val prev2Token = when {
            beforeLast.isEmpty() -> ""
            prev2Sep >= 0 -> beforeLast.substring(prev2Sep + 1)
            else -> beforeLast
        }
        previousWord = lastToken.takeIf { token -> token.any { it.isLetter() } }?.lowercase()
        previousPreviousWord = prev2Token.takeIf { token -> token.any { it.isLetter() } }?.lowercase()
    }

    private fun updateAutoCapitalization() {
        if (shiftState == ShiftState.CAPS_LOCK) return
        if (!prefs.autoCapitalizeEnabled || currentMode != KeyboardMode.ALPHA || fieldPolicy.isPasswordOrSensitive) {
            shiftState = ShiftState.OFF
            return
        }
        val ic = currentInputConnection
        val capsMode = ic?.getCursorCapsMode(
            currentInputEditorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT
        ) ?: 0
        val before = ic?.getTextBeforeCursor(24, 0)?.toString().orEmpty()
        val atSentenceBoundary = before.isEmpty() ||
            isSentenceBoundaryChar(before.trimEnd().lastOrNull(), includeNewline = true)
        shiftState = if (capsMode != 0 || atSentenceBoundary) ShiftState.ONCE else ShiftState.OFF
    }

    private fun isSentenceBoundaryChar(ch: Char?, includeNewline: Boolean = false): Boolean =
        when (ch) {
            '.', '?', '!' -> true
            '\n' -> includeNewline
            else -> false
        }

    /**
     * Keeps the in-memory engine in step with the learned-words file
     * and the learn toggle:
     * - a Settings wipe (learnedClearedAt bump) rebuilds the engine
     *   immediately, so cleared words stop surfacing in-session;
     * - enabling learning loads the file now (not at next IME restart);
     * - disabling learning unloads immediately.
     * Idempotent; safe to call from every preference application.
     */
    private fun syncLearnState() {
        val scUpdated = prefs.shortcutsUpdatedAt
        if (scUpdated != lastSeenShortcutsAt) {
            lastSeenShortcutsAt = scUpdated
            userShortcuts = userShortcutsStore.load()
        }
        if (!engineReady) return
        val clearedAt = prefs.learnedClearedAt
        if (clearedAt != lastSeenClearedAt) {
            lastSeenClearedAt = clearedAt
            predictionEngine.clearUserWords()
            learnWordsLoaded = false
        }
        if (prefs.learnWordsLocally && !learnWordsLoaded) {
            learnWordsLoaded = true
            bgExecutor.execute {
                runCatching {
                    predictionEngine.setUserWords(userLexiconStore.load())
                    predictionEngine.setUserWordPairs(userBigramStore.load())
                }.onFailure { err ->
                    Log.e(TAG, "Failed to load local user lexicon", err)
                }
                mainHandler.post { refreshSuggestions() }
            }
        } else if (!prefs.learnWordsLocally && learnWordsLoaded) {
            learnWordsLoaded = false
            predictionEngine.clearUserWords()
        }
    }

    private fun maybeLearnWord(word: String) {
        if (incognitoOverride || !prefs.learnWordsLocally || !fieldPolicy.allowLearning) return
        val clean = word.trim()
        if (clean.length < 2) return
        predictionEngine.recordUserWord(clean)
        bgExecutor.execute { userLexiconStore.recordWord(clean) }
        // Pair learning: both commit sites call setPreviousWord(chosen)
        // before maybeLearnWord, so previousPreviousWord is the word
        // right before this one — the (previous -> chosen) pair.
        val prev = previousPreviousWord
        if (prev != null && prev.length >= 2 && !prev.equals(clean, ignoreCase = true)) {
            predictionEngine.recordUserWordPair(prev, clean)
            bgExecutor.execute { userBigramStore.recordPair(prev, clean) }
        }
    }

    private fun refreshSuggestions() {
        val strip = suggestionStrip ?: return
        if (voiceController.isActive()) return
        if (fieldPolicy.isPasswordOrSensitive) {
            strip.setSuggestions(emptyList())
            keyboardView?.setLikelyNextChars(emptySet())
            lastAutoCommitCandidate = null
            return
        }

        val actionChips = ArrayList<Suggestion>(2)
        val deleted = lastDeletedChunk
        if (!deleted.isNullOrEmpty() && composingWord.isEmpty()) {
            val preview = deleted.trim().let { if (it.length > 14) "…" + it.takeLast(13) else it }
            actionChips.add(
                Suggestion(
                    text = "↩ $preview",
                    commitTextOverride = deleted,
                    appendSpace = false,
                    isActionChip = true,
                    actionKind = "undo_delete"
                )
            )
        } else {
            val chip = freshSmartChip
            if (chip != null &&
                composingWord.isEmpty() &&
                System.currentTimeMillis() - chip.third <= SMART_CHIP_TTL_MS
            ) {
                val (kind, value, _) = chip
                val icon = when (kind) {
                    "otp" -> "📋"
                    "url" -> "🔗"
                    "phone" -> "☎"
                    else -> "📋"
                }
                val label = if (value.length > 18) value.take(17) + "…" else value
                actionChips.add(
                    Suggestion(
                        text = "$icon $label",
                        commitTextOverride = value,
                        appendSpace = false,
                        isActionChip = true,
                        actionKind = "smart_paste"
                    )
                )
            }
        }

        if (!fieldPolicy.allowPredictions || !prefs.predictionsEnabled || !predictionEngine.isLoaded) {
            strip.setSuggestions(actionChips)
            keyboardView?.setLikelyNextChars(emptySet())
            lastAutoCommitCandidate = null
            return
        }

        val comp = composingWord.toString()
        val shortcutMatch = if (comp.isNotEmpty()) userShortcuts[comp.lowercase()] else null
        if (shortcutMatch != null) {
            val label = if (shortcutMatch.length > 18) shortcutMatch.take(17) + "…" else shortcutMatch
            actionChips.add(
                Suggestion(
                    text = label,
                    commitTextOverride = shortcutMatch,
                    appendSpace = true,
                    isActionChip = true,
                    actionKind = "shortcut"
                )
            )
        }

        val res = predictionEngine.suggest(
            composing = comp,
            previousWord = previousWord,
            // Two pages of three: the strip pages through these with ›.
            maxResults = 6,
            enableShorthand = prefs.shorthandExpansionEnabled,
            enableAutocorrect = prefs.autocorrectEnabled && fieldPolicy.allowAutocorrect,
            previousPreviousWord = previousPreviousWord
        )
        lastAutoCommitCandidate = res.autoCommitCandidate

        // Feed likely next letters for invisible dynamic hit-target bias.
        if (comp.isNotEmpty()) {
            val nextChars = HashSet<Char>(res.suggestions.size)
            for (s in res.suggestions) {
                if (s.text.length > comp.length && s.text.startsWith(comp, ignoreCase = true)) {
                    nextChars.add(s.text[comp.length].lowercaseChar())
                }
            }
            keyboardView?.setLikelyNextChars(nextChars)
        } else {
            keyboardView?.setLikelyNextChars(emptySet())
        }

        val combined = ArrayList<Suggestion>(res.suggestions.size + actionChips.size + 1)
        combined.addAll(actionChips)
        combined.addAll(res.suggestions)

        // Contextual emoji prediction (1 chip in slot 2 when available).
        if (WBoardRust.available) {
            val emojiQuery = if (comp.isNotEmpty()) comp else previousWord.orEmpty()
            if (emojiQuery.length >= 2) {
                val emoji = runCatching { WBoardRust.nativePredictEmoji(emojiQuery) }.getOrDefault("")
                if (emoji.isNotEmpty()) {
                    val emojiChip = Suggestion(
                        text = emoji,
                        commitTextOverride = emoji,
                        appendSpace = false,
                        isActionChip = true,
                        actionKind = "emoji"
                    )
                    val insertAt = minOf(2, combined.size)
                    combined.add(insertAt, emojiChip)
                }
            }
        }

        strip.setSuggestions(combined)
    }

    private fun applyPreferencesAndTheme() {
        currentTheme = KeyboardTheme.resolve(this, prefs.themeMode)
        rootContainer?.setBackgroundColor(currentTheme.background)
        keyboardStack?.setBackgroundColor(currentTheme.background)
        applyThemeToWindow(currentTheme)
        suggestionStrip?.apply {
            applyTheme(currentTheme)
            setPolicyState(
                passwordMode = fieldPolicy.isPasswordOrSensitive,
                incognitoMode = incognitoOverride
            )
        }
        if (!prefs.clipboardEnabled || fieldPolicy.isPasswordOrSensitive) {
            setClipboardOpen(false)
        } else if (isClipboardOpen) {
            clipboardPanel?.apply {
                setTargetHeightPx(keyboardView?.currentTargetHeightPx() ?: 0)
                setIncognitoState(incognitoOverride)
                applyTheme(currentTheme)
            }
        }
        if (isTextEditOpen) {
            textEditPanel?.apply {
                setTargetHeightPx(keyboardView?.currentTargetHeightPx() ?: 0)
                applyTheme(currentTheme)
            }
        }
        refreshKeyboardView()
        applyOneHandedMode()
        syncLearnState()
    }

    /**
     * One-handed mode: shrink the input view to 82% width and hug the
     * left/right edge (the IME window frame owns the remaining space).
     */
    private fun applyOneHandedMode() {
        val container = rootContainer ?: return
        val params = container.layoutParams as? FrameLayout.LayoutParams ?: return
        when (prefs.oneHandedMode) {
            WBoardPrefs.OneHandedMode.OFF -> {
                params.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                params.gravity = Gravity.BOTTOM
            }
            WBoardPrefs.OneHandedMode.LEFT -> {
                params.width = (resources.displayMetrics.widthPixels * 0.82f).toInt()
                params.gravity = Gravity.BOTTOM or Gravity.START
            }
            WBoardPrefs.OneHandedMode.RIGHT -> {
                params.width = (resources.displayMetrics.widthPixels * 0.82f).toInt()
                params.gravity = Gravity.BOTTOM or Gravity.END
            }
        }
        container.layoutParams = params
    }

    /**
     * Paints everything *around* the input view with the keyboard theme:
     * the IME window background, its decor view, and the navigation bar.
     * Without this, the strip below the keyboard (the gesture-navigation
     * inset area) keeps the platform-default window color — white — even
     * in dark mode. Icon appearance follows the theme's dark flag.
     */
    private fun applyThemeToWindow(theme: KeyboardTheme) {
        runCatching {
            val dlg: android.app.Dialog = window ?: return
            val win = dlg.window ?: return
            win.setBackgroundDrawable(ColorDrawable(theme.background))
            win.decorView.setBackgroundColor(theme.background)
            win.navigationBarColor = theme.background
            WindowCompat.getInsetsController(win, win.decorView).apply {
                isAppearanceLightNavigationBars = !theme.isDark
                isAppearanceLightStatusBars = !theme.isDark
            }
        }
    }

    private fun refreshKeyboardView() {
        keyboardView?.apply {
            applyTheme(currentTheme)
            setSplitLayoutEnabled(prefs.oneHandedMode == WBoardPrefs.OneHandedMode.OFF)
            setRecentEmojis(prefs.getRecentEmojis())
            configure(
                mode = currentMode,
                shiftState = shiftState,
                showNumberRow = prefs.showNumberRow,
                heightScale = activeHeightScale ?: prefs.heightPreset.scale,
                keyPopupEnabled = prefs.keyPopupEnabled,
                hapticsEnabled = prefs.hapticFeedbackEnabled,
                enterLabel = resolveEnterLabel(currentInputEditorInfo),
                hapticIntensityMs = prefs.hapticIntensity.durationMs,
                keySoundEnabled = prefs.keySoundEnabled
            )
        }
    }

    /**
     * Enter key caption, resolved by the same [EnterActionResolver] that
     * decides what Enter actually does — so the key never promises "Cari"
     * while inserting a newline (or vice versa).
     */
    private fun resolveEnterLabel(info: EditorInfo?): String =
        EnterActionResolver.resolve(
            imeOptions = info?.imeOptions ?: 0,
            inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT,
            customActionId = info?.actionId ?: 0,
            customActionLabel = info?.actionLabel?.toString()
        ).label

    companion object {
        private const val TAG = "WBoardImeService"
        private const val DOUBLE_TAP_WINDOW_MS = 380L
        private const val MAX_RECOMPOSE_CHARS = 64
        private const val SMART_CHIP_TTL_MS = 60_000L
    }
}
