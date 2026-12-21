package com.wboard.ime.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.PopupWindow
import com.wboard.ime.R
import com.wboard.ime.ui.KeyboardTheme
import kotlin.math.abs

/**
 * Hardware-accelerated Canvas keyboard view with:
 * - Instant ACTION_DOWN shift & zero-allocation draw loop
 * - Constant height across all layouts (ALPHA, SYMBOLS, MORE_SYMBOLS, NUMERIC)
 * - Spacebar horizontal swipe cursor movement + hold for Indonesian voice input
 * - Hold '?123' for Clipboard, hold ',' for Settings
 * - Dynamic top-row long-press (symbols when number row is shown, numbers when hidden)
 */
class WBoardKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onKeyInput(code: Int, text: String?)
        fun onKeyHoldAction(action: HoldAction)
        fun onDeleteWord()
        fun onMoveCursor(deltaChars: Int)
    }

    private data class KeyBox(
        val spec: KeySpec,
        val rect: RectF
    )

    var listener: Listener? = null

    private var theme: KeyboardTheme = KeyboardTheme.LIGHT
    private var mode: KeyboardMode = KeyboardMode.ALPHA
    private var shiftState: ShiftState = ShiftState.OFF
    private var showNumberRow: Boolean = false
    private var heightScale: Float = 1.0f
    private var keyPopupEnabled: Boolean = true
    private var hapticsEnabled: Boolean = true
    private var hapticIntensityMs: Int = 22
    private var keySoundEnabled: Boolean = false
    private var enterLabel: String = "↵"

    // Live-read so display/font-scale changes after construction are
    // picked up on the next layout instead of staying stale until the
    // IME process restarts.
    private val density: Float
        get() = resources.displayMetrics.density
    private val keyBoxes = ArrayList<KeyBox>(52)

    private val vibrator: Vibrator? by lazy {
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var pressedKey: KeyBox? = null
    private var spaceSwipeActive: Boolean = false
    private var spaceSwipeAnchorX: Float = 0f
    private var spaceStepPx = 14f * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // Long-press popup state
    private var longPressKey: KeyBox? = null
    private var longPressOptionRects: List<RectF> = emptyList()
    private var selectedLongPressIndex: Int = 0

    // Backspace repeat state
    private var backspaceHeldMillis: Long = 0L
    private val handler = Handler(Looper.getMainLooper())

    private val normalTypeface: Typeface = Typeface.DEFAULT
    private val boldTypeface: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        textSize = 9.5f * density
    }
    private val microIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val microFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }

    // Key-press preview balloon lives in its own PopupWindow so it can
    // be placed absolutely above the key on screen — including the top
    // row (qwertyuiop / number row), where an in-view canvas drawing
    // would be clipped to the view top and land behind the fingertip.
    // Non-touchable: touches keep reaching this view (slide/long-press).
    private val previewPopupView = KeyPreviewPopupView(context)
    private val previewWindow = PopupWindow(
        previewPopupView,
        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
        false
    ).apply {
        isTouchable = false
        isFocusable = false
        isOutsideTouchable = false
        setBackgroundDrawable(null)
    }

    init {
        setImportantForAccessibility(1) // View.IMPORTANT_YES
        refreshDensityPaints()
    }

    private fun refreshDensityPaints() {
        spaceStepPx = 14f * density
        hintPaint.textSize = 9.5f * density
        microIconPaint.strokeWidth = 1.25f * density
        popupBorderPaint.strokeWidth = 1.1f * density
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dismissPreviewPopup()
        refreshDensityPaints()
        requestLayout()
        if (width > 0 && height > 0) {
            layoutKeys(width, height)
        }
        invalidate()
    }

    private val tempRect = RectF()
    private val popupContainerRect = RectF()

    private val longPressRunnable = Runnable {
        val key = pressedKey ?: return@Runnable
        if (key.spec.code == KeyCode.BACKSPACE) return@Runnable

        if (key.spec.holdAction != HoldAction.NONE) {
            val action = key.spec.holdAction
            pressedKey = null
            spaceSwipeActive = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            performHapticIfEnabled()
            invalidate()
            listener?.onKeyHoldAction(action)
            return@Runnable
        }

        if (key.spec.longPressOptions.isNotEmpty()) {
            longPressKey = key
            selectedLongPressIndex = 0
            buildLongPressPopupRects(key)
            dismissPreviewPopup()
            performHapticIfEnabled()
            invalidate()
        }
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            val key = pressedKey
            if (key == null || key.spec.code != KeyCode.BACKSPACE) return
            backspaceHeldMillis += REPEAT_INTERVAL_MS
            if (backspaceHeldMillis >= WORD_DELETE_THRESHOLD_MS) {
                listener?.onDeleteWord()
            } else {
                listener?.onKeyInput(KeyCode.BACKSPACE, null)
            }
            handler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    fun applyTheme(newTheme: KeyboardTheme) {
        if (theme != newTheme) {
            theme = newTheme
            invalidate()
        }
    }

    fun configure(
        mode: KeyboardMode,
        shiftState: ShiftState,
        showNumberRow: Boolean,
        heightScale: Float,
        keyPopupEnabled: Boolean,
        hapticsEnabled: Boolean,
        enterLabel: String,
        hapticIntensityMs: Int = 22,
        keySoundEnabled: Boolean = false
    ) {
        val heightChanged = this.showNumberRow != showNumberRow || this.heightScale != heightScale
        val modeChanged = this.mode != mode
        val visualChanged = heightChanged ||
            modeChanged ||
            this.shiftState != shiftState ||
            this.keyPopupEnabled != keyPopupEnabled ||
            this.hapticsEnabled != hapticsEnabled ||
            this.enterLabel != enterLabel

        this.mode = mode
        this.shiftState = shiftState
        this.showNumberRow = showNumberRow
        this.heightScale = heightScale
        this.keyPopupEnabled = keyPopupEnabled
        this.hapticsEnabled = hapticsEnabled
        this.enterLabel = enterLabel
        this.hapticIntensityMs = hapticIntensityMs
        this.keySoundEnabled = keySoundEnabled

        if (heightChanged) {
            requestLayout()
        }
        if (modeChanged || heightChanged) {
            layoutKeys(width, height)
        }
        if (visualChanged) {
            invalidate()
        }
        if (modeChanged) {
            // Virtual view ids are positional: their labels change with
            // the mode, so tell accessibility services to re-read.
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, computeKeyboardHeightPx())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed || keyBoxes.isEmpty()) {
            layoutKeys(right - left, bottom - top)
        }
    }

    fun currentTargetHeightPx(): Int = computeKeyboardHeightPx()

    private fun computeKeyboardHeightPx(): Int {
        val rowCount = if (showNumberRow) 5 else 4
        val rowH = if (showNumberRow) 46f * density * heightScale else 52f * density * heightScale
        val rowGap = 6f * density
        val padVertical = 14f * density
        return (rowCount * rowH + (rowCount - 1) * rowGap + padVertical).toInt()
    }

    private fun layoutKeys(totalW: Int, totalH: Int) {
        keyBoxes.clear()
        if (totalW <= 0 || totalH <= 0) return

        val rows = KeyboardLayouts.rowsFor(mode, showNumberRow)
        val padH = 4f * density
        val padTop = 6f * density
        val padBottom = 8f * density
        val rowGap = 6f * density
        val keyGap = 4.5f * density

        val availH = totalH - padTop - padBottom - rowGap * (rows.size - 1)
        val rowH = availH / rows.size

        for (rIndex in rows.indices) {
            val row = rows[rIndex]
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()

            val isNineKeyAlphaRow = mode == KeyboardMode.ALPHA &&
                ((showNumberRow && rIndex == 2) || (!showNumberRow && rIndex == 1))
            val sideInset = if (isNineKeyAlphaRow) totalW * 0.048f else 0f

            val rowLeft = padH + sideInset
            val rowAvailW = (totalW - padH * 2f - sideInset * 2f) - keyGap * (row.size - 1)
            val top = padTop + rIndex * (rowH + rowGap)
            val bottom = top + rowH

            var cursorX = rowLeft
            for (spec in row) {
                val kw = rowAvailW * (spec.weight / totalWeight)
                keyBoxes.add(KeyBox(spec, RectF(cursorX, top, cursorX + kw, bottom)))
                cursorX += kw + keyGap
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        bgPaint.color = theme.background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cornerRadius = 7.5f * density
        for (i in 0 until keyBoxes.size) {
            val box = keyBoxes[i]
            val spec = box.spec
            val isPressed = box == pressedKey && !spaceSwipeActive
            keyPaint.color = when {
                spec.isAccent -> if (isPressed) theme.keyPressedBg else theme.accentBg
                isPressed -> theme.keyPressedBg
                spec.code == KeyCode.SHIFT && shiftState == ShiftState.CAPS_LOCK -> theme.chipHighlightBg
                spec.isSpecial -> theme.specialKeyBg
                else -> theme.keyBg
            }
            canvas.drawRoundRect(box.rect, cornerRadius, cornerRadius, keyPaint)

            val label = resolveLabel(spec)
            val isSmallText = label.length > 2
            labelPaint.textSize = when {
                spec.code == KeyCode.SPACE -> 12f * density
                isSmallText -> 13f * density
                else -> 19.5f * density
            }
            labelPaint.typeface = if (spec.isAccent || (spec.code == KeyCode.SHIFT && shiftState != ShiftState.OFF)) {
                boldTypeface
            } else {
                normalTypeface
            }
            labelPaint.color = when {
                spec.isAccent -> theme.accentText
                spec.code == KeyCode.SPACE -> theme.textSecondary
                spec.code == KeyCode.SHIFT && shiftState != ShiftState.OFF -> theme.accentBg
                else -> theme.textPrimary
            }
            // Shrink long contextual labels (Enter: "Selesai", "Kembali", a
            // custom app label, ...) to fit the key instead of overflowing.
            if (isSmallText) {
                val availW = box.rect.width() - 10f * density
                while (labelPaint.textSize > 8f * density &&
                    labelPaint.measureText(label) > availW
                ) {
                    labelPaint.textSize -= 1f * density
                }
            }
            val ly = box.rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(label, box.rect.centerX(), ly, labelPaint)

            val hint = spec.hint
            if (hint != null) {
                hintPaint.color = theme.textSecondary
                canvas.drawText(
                    hint,
                    box.rect.right - 4.5f * density,
                    box.rect.top + 11f * density,
                    hintPaint
                )
            } else if (spec.holdAction != HoldAction.NONE) {
                drawHoldActionMicroHint(canvas, box, spec.holdAction)
            }
        }

        val lpKey = longPressKey
        if (lpKey != null && longPressOptionRects.isNotEmpty()) {
            drawLongPressPopup(canvas, lpKey)
        }
        // Key-press preview is drawn by the PopupWindow (showPreviewPopup),
        // not here, so it can float absolutely above the top row.
    }

    private fun drawHoldActionMicroHint(canvas: Canvas, box: KeyBox, action: HoldAction) {
        microIconPaint.color = theme.textSecondary
        microFillPaint.color = theme.textSecondary
        when (action) {
            HoldAction.CLIPBOARD -> {
                val cx = box.rect.right - 8f * density
                val cy = box.rect.top + 8.5f * density
                tempRect.set(cx - 2.6f * density, cy - 3.2f * density, cx + 2.6f * density, cy + 3.4f * density)
                canvas.drawRoundRect(tempRect, 1f * density, 1f * density, microIconPaint)
                canvas.drawLine(cx - 1.3f * density, cy - 3.6f * density, cx + 1.3f * density, cy - 3.6f * density, microIconPaint)
            }
            HoldAction.SETTINGS -> {
                val cx = box.rect.right - 8f * density
                val cy = box.rect.top + 8.5f * density
                canvas.drawCircle(cx, cy, 2.3f * density, microIconPaint)
                canvas.drawCircle(cx, cy, 0.8f * density, microFillPaint)
            }
            HoldAction.VOICE -> {
                val cx = box.rect.right - 13f * density
                val cy = box.rect.centerY()
                val cw = 2.0f * density
                val ch = 3.2f * density
                tempRect.set(cx - cw, cy - ch - 0.5f * density, cx + cw, cy + 0.8f * density)
                canvas.drawRoundRect(tempRect, cw, cw, microFillPaint)
                val ar = 3.4f * density
                tempRect.set(cx - ar, cy - 2.0f * density, cx + ar, cy + 2.6f * density)
                canvas.drawArc(tempRect, 0f, 180f, false, microIconPaint)
                canvas.drawLine(cx, cy + 2.6f * density, cx, cy + 4.5f * density, microIconPaint)
            }
            HoldAction.NONE -> Unit
        }
    }

    /**
     * Vertical placement for the in-view long-press strip: always above
     * the key with a generous gap. The pressing fingertip ends at the
     * contact point and the finger extends downward from there, so
     * below the key is exactly where the finger body hides content;
     * above the key stays visible. On the top row the strip clamps to
     * the view top (its glyphs still sit above the contact point).
     */
    private fun popupTopFor(box: KeyBox, popupHeight: Float): Float {
        val gapAbove = 10f * density + box.rect.height() * 0.35f
        return (box.rect.top - gapAbove - popupHeight).coerceAtLeast(2f * density)
    }

    /**
     * Key-press preview balloon, shown in a PopupWindow at an absolute
     * screen position above the pressed key. Using a window (instead
     * of drawing on this view's canvas) means the top row's balloon is
     * not clipped to the view's top edge: it floats fully above the
     * qwertyuiop / number-row keys, clear of the fingertip.
     */
    private fun refreshPreviewPopup() {
        val pk = pressedKey
        if (keyPopupEnabled && !spaceSwipeActive && longPressKey == null &&
            pk != null && !pk.spec.isSpecial && pk.spec.code != KeyCode.SPACE
        ) {
            showPreviewPopup(pk)
        } else {
            dismissPreviewPopup()
        }
    }

    private fun showPreviewPopup(box: KeyBox) {
        val popupH = box.rect.height() * 1.12f
        val popupW = (box.rect.width() * 1.28f).coerceAtLeast(38f * density)
        previewPopupView.setContent(resolveLabel(box.spec))

        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val gap = 10f * density + box.rect.height() * 0.35f
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        val x = (loc[0] + box.rect.centerX() - popupW / 2f)
            .coerceIn(4f * density, (screenW - popupW - 4f * density).coerceAtLeast(4f * density))
        val y = (loc[1] + box.rect.top - gap - popupH).coerceAtLeast(0f)

        if (previewWindow.isShowing) previewWindow.dismiss()
        previewWindow.width = popupW.toInt()
        previewWindow.height = popupH.toInt()
        runCatching {
            previewWindow.showAtLocation(this, Gravity.NO_GRAVITY, x.toInt(), y.toInt())
        }
    }

    private fun dismissPreviewPopup() {
        if (previewWindow.isShowing) previewWindow.dismiss()
    }

    /** Balloon content for [previewWindow]; reads theme/density live. */
    private inner class KeyPreviewPopupView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
        private val balloonRect = RectF()
        private var label: String = ""

        fun setContent(text: String) {
            label = text
            bgPaint.color = theme.popupBg
            borderPaint.color = theme.divider
            borderPaint.strokeWidth = 1.1f * density
            textPaint.color = theme.textPrimary
            textPaint.textSize = 23f * density
            textPaint.typeface = boldTypeface
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            balloonRect.set(0f, 0f, w.toFloat(), h.toFloat())
        }

        override fun onDraw(canvas: Canvas) {
            val r = 9f * density
            canvas.drawRoundRect(balloonRect, r, r, bgPaint)
            canvas.drawRoundRect(balloonRect, r, r, borderPaint)
            val ty = balloonRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, balloonRect.centerX(), ty, textPaint)
        }
    }

    private fun buildLongPressPopupRects(box: KeyBox) {
        val options = box.spec.longPressOptions
        if (options.isEmpty()) {
            longPressOptionRects = emptyList()
            return
        }
        val optW = 36f * density
        val optH = 42f * density
        val totalW = optW * options.size
        val startX = (box.rect.centerX() - totalW / 2f)
            .coerceIn(6f * density, (width - totalW - 6f * density).coerceAtLeast(6f * density))
        val top = popupTopFor(box, optH)

        val rects = ArrayList<RectF>(options.size)
        for (i in options.indices) {
            rects.add(RectF(startX + i * optW, top, startX + (i + 1) * optW, top + optH))
        }
        longPressOptionRects = rects
    }

    private fun drawLongPressPopup(canvas: Canvas, box: KeyBox) {
        val options = box.spec.longPressOptions
        if (longPressOptionRects.isEmpty() || options.isEmpty()) return
        popupContainerRect.set(
            longPressOptionRects.first().left - 3f * density,
            longPressOptionRects.first().top - 3f * density,
            longPressOptionRects.last().right + 3f * density,
            longPressOptionRects.last().bottom + 3f * density
        )
        popupPaint.color = theme.popupBg
        popupBorderPaint.color = theme.divider
        canvas.drawRoundRect(popupContainerRect, 10f * density, 10f * density, popupPaint)
        canvas.drawRoundRect(popupContainerRect, 10f * density, 10f * density, popupBorderPaint)

        for (i in options.indices) {
            val r = longPressOptionRects[i]
            if (i == selectedLongPressIndex) {
                keyPaint.color = theme.accentBg
                canvas.drawRoundRect(r, 7f * density, 7f * density, keyPaint)
                labelPaint.color = theme.accentText
            } else {
                labelPaint.color = theme.textPrimary
            }
            labelPaint.textSize = 18f * density
            labelPaint.typeface = normalTypeface
            val ty = r.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(options[i], r.centerX(), ty, labelPaint)
        }
    }

    private fun resolveLabel(spec: KeySpec): String {
        return when (spec.code) {
            KeyCode.ENTER -> enterLabel
            KeyCode.SHIFT -> when (shiftState) {
                ShiftState.OFF -> "⇧"
                ShiftState.ONCE -> "⬆"
                ShiftState.CAPS_LOCK -> "⇪"
            }
            else -> {
                if (spec.code > 0 && spec.label.length == 1 && spec.label[0].isLetter() &&
                    shiftState != ShiftState.OFF
                ) {
                    spec.label.uppercase()
                } else {
                    spec.label
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val index = event.actionIndex

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                handlePressDown(event.x, event.y)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val prev = pressedKey
                if (prev != null && prev.spec.code != KeyCode.SHIFT && !spaceSwipeActive && longPressKey == null) {
                    commitKey(prev)
                }
                cancelPendingTimers()
                activePointerId = event.getPointerId(index)
                handlePressDown(event.getX(index), event.getY(index))
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId)
                if (pIdx < 0) return true
                val x = event.getX(pIdx)
                val y = event.getY(pIdx)

                if (longPressKey != null && longPressOptionRects.isNotEmpty()) {
                    var bestIdx = 0
                    var bestDist = Float.MAX_VALUE
                    for (i in longPressOptionRects.indices) {
                        val d = abs(x - longPressOptionRects[i].centerX())
                        if (d < bestDist) {
                            bestDist = d
                            bestIdx = i
                        }
                    }
                    if (bestIdx != selectedLongPressIndex) {
                        selectedLongPressIndex = bestIdx
                        invalidate()
                    }
                    return true
                }

                val cur = pressedKey
                if (cur != null && cur.spec.code == KeyCode.SPACE) {
                    val dx = x - spaceSwipeAnchorX
                    if (!spaceSwipeActive && abs(dx) > touchSlop) {
                        spaceSwipeActive = true
                        handler.removeCallbacks(longPressRunnable)
                        spaceSwipeAnchorX = x
                        dismissPreviewPopup()
                        invalidate()
                    } else if (spaceSwipeActive && abs(dx) >= spaceStepPx) {
                        val steps = (dx / spaceStepPx).toInt()
                        if (steps != 0) {
                            spaceSwipeAnchorX += steps * spaceStepPx
                            listener?.onMoveCursor(steps)
                        }
                    }
                    return true
                }

                val underFinger = findKeyAt(x, y)
                if (underFinger != pressedKey && pressedKey?.spec?.code != KeyCode.BACKSPACE) {
                    cancelPendingTimers()
                    pressedKey = underFinger
                    if (underFinger != null &&
                        (underFinger.spec.holdAction != HoldAction.NONE || underFinger.spec.longPressOptions.isNotEmpty())
                    ) {
                        handler.postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
                    }
                    refreshPreviewPopup()
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pid = event.getPointerId(index)
                if (pid != activePointerId) return true
                handleRelease()
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelPendingTimers()
                dismissPreviewPopup()
                pressedKey = null
                longPressKey = null
                longPressOptionRects = emptyList()
                spaceSwipeActive = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
            }
        }
        return true
    }

    private fun handlePressDown(x: Float, y: Float) {
        cancelPendingTimers()
        longPressKey = null
        longPressOptionRects = emptyList()
        spaceSwipeActive = false
        backspaceHeldMillis = 0L

        val hit = findKeyAt(x, y)
        pressedKey = hit
        if (hit != null) {
            performHapticIfEnabled()
            if (keySoundEnabled) {
                playSoundEffect(SoundEffectConstants.CLICK)
            }
            when {
                // Shift toggles immediately on touch-down for zero-lag responsiveness.
                hit.spec.code == KeyCode.SHIFT -> {
                    listener?.onKeyInput(KeyCode.SHIFT, null)
                }
                hit.spec.code == KeyCode.SPACE -> {
                    spaceSwipeAnchorX = x
                    handler.postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
                }
                hit.spec.code == KeyCode.BACKSPACE -> {
                    handler.postDelayed(backspaceRepeatRunnable, INITIAL_REPEAT_DELAY_MS)
                }
                hit.spec.holdAction != HoldAction.NONE || hit.spec.longPressOptions.isNotEmpty() -> {
                    handler.postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
                }
            }
        }
        refreshPreviewPopup()
        invalidate()
    }

    private fun handleRelease() {
        cancelPendingTimers()
        dismissPreviewPopup()
        val lpKey = longPressKey
        if (lpKey != null && lpKey.spec.longPressOptions.isNotEmpty()) {
            val chosen = lpKey.spec.longPressOptions.getOrNull(selectedLongPressIndex)
            if (chosen != null) {
                listener?.onKeyInput(chosen[0].code, chosen)
            }
        } else if (!spaceSwipeActive) {
            val key = pressedKey
            if (key != null &&
                key.spec.code != KeyCode.SHIFT &&
                !(key.spec.code == KeyCode.BACKSPACE && backspaceHeldMillis > 0L)
            ) {
                commitKey(key)
            }
        }
        pressedKey = null
        longPressKey = null
        longPressOptionRects = emptyList()
        spaceSwipeActive = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        invalidate()
    }

    private fun commitKey(box: KeyBox) {
        val spec = box.spec
        if (spec.code < 0) {
            listener?.onKeyInput(spec.code, null)
        } else {
            val out = resolveLabel(spec)
            listener?.onKeyInput(out[0].code, out)
        }
    }

    private fun findKeyAt(x: Float, y: Float): KeyBox? {
        for (i in 0 until keyBoxes.size) {
            val box = keyBoxes[i]
            if (box.rect.contains(x, y)) return box
        }
        var nearest: KeyBox? = null
        var bestDist = Float.MAX_VALUE
        for (i in 0 until keyBoxes.size) {
            val box = keyBoxes[i]
            val dx = when {
                x < box.rect.left -> box.rect.left - x
                x > box.rect.right -> x - box.rect.right
                else -> 0f
            }
            val dy = when {
                y < box.rect.top -> box.rect.top - y
                y > box.rect.bottom -> y - box.rect.bottom
                else -> 0f
            }
            val dist = dx * dx + dy * dy
            if (dist < bestDist) {
                bestDist = dist
                nearest = box
            }
        }
        return if (bestDist <= (18f * density) * (18f * density)) nearest else null
    }

    private fun cancelPendingTimers() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(backspaceRepeatRunnable)
    }

    private fun performHapticIfEnabled() {
        if (!hapticsEnabled) return
        val vib = vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && vib != null && vib.hasVibrator()) {
            runCatching {
                vib.vibrate(
                    VibrationEffect.createOneShot(
                        hapticIntensityMs.toLong().coerceAtLeast(1L),
                        VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )
            }
        } else {
            performHapticFeedback(
                HapticFeedbackConstants.KEYBOARD_TAP,
                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
            )
        }
    }

    // --- Accessibility -------------------------------------------------
    // The keys are drawn on Canvas, so expose one virtual view per key
    // with its bounds and spoken label; ACTION_CLICK commits the key
    // exactly like a tap (TalkBack double-tap).

    private fun accessibilityLabelFor(spec: KeySpec): String = when (spec.code) {
        KeyCode.SHIFT -> context.getString(R.string.a11y_key_shift)
        KeyCode.BACKSPACE -> context.getString(R.string.a11y_key_backspace)
        KeyCode.SPACE -> context.getString(R.string.a11y_key_space)
        KeyCode.MODE_SYMBOLS -> context.getString(R.string.a11y_key_symbols)
        KeyCode.MODE_ALPHA -> context.getString(R.string.a11y_key_alpha)
        KeyCode.MODE_MORE_SYMBOLS -> context.getString(R.string.a11y_key_more_symbols)
        KeyCode.MODE_EMOJI -> context.getString(R.string.a11y_key_emoji)
        else -> resolveLabel(spec)
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider {
        return object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
                if (virtualViewId < 0) {
                    // Root (host) node: enumerate the key virtual views
                    // as children so services can discover them.
                    val rootInfo = AccessibilityNodeInfo.obtain(this@WBoardKeyboardView)
                    for (i in keyBoxes.indices) {
                        rootInfo.addChild(this@WBoardKeyboardView, i)
                    }
                    return rootInfo
                }
                val box = keyBoxes.getOrNull(virtualViewId) ?: return null
                val info = AccessibilityNodeInfo.obtain(
                    this@WBoardKeyboardView, virtualViewId
                )
                info.setBoundsInParent(
                    android.graphics.Rect(
                        box.rect.left.toInt(),
                        box.rect.top.toInt(),
                        box.rect.right.toInt(),
                        box.rect.bottom.toInt()
                    )
                )
                info.className = android.widget.Button::class.java.name
                info.isClickable = true
                info.isEnabled = this@WBoardKeyboardView.isEnabled
                val label = accessibilityLabelFor(box.spec)
                info.text = label
                info.contentDescription = label
                return info
            }

            override fun findAccessibilityNodeInfosByText(
                text: String?,
                virtualViewId: Int
            ): MutableList<AccessibilityNodeInfo>? {
                val out = ArrayList<AccessibilityNodeInfo>()
                if (!text.isNullOrEmpty()) {
                    val candidates: List<Int> = if (virtualViewId < 0) {
                        keyBoxes.indices.toList()
                    } else {
                        listOf(virtualViewId)
                    }
                    for (i in candidates) {
                        val box = keyBoxes.getOrNull(i) ?: continue
                        val label = accessibilityLabelFor(box.spec)
                        if (label.contains(text, ignoreCase = true)) {
                            createAccessibilityNodeInfo(i)?.let { out.add(it) }
                        }
                    }
                }
                return out
            }

            override fun performAction(
                virtualViewId: Int,
                action: Int,
                arguments: Bundle?
            ): Boolean {
                if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
                val box = keyBoxes.getOrNull(virtualViewId) ?: return false
                if (box.spec.code == KeyCode.SHIFT) {
                    listener?.onKeyInput(KeyCode.SHIFT, null)
                } else {
                    commitKey(box)
                }
                return true
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingTimers()
        dismissPreviewPopup()
    }

    companion object {
        private const val LONG_PRESS_DELAY_MS = 320L
        private const val INITIAL_REPEAT_DELAY_MS = 340L
        private const val REPEAT_INTERVAL_MS = 50L
        private const val WORD_DELETE_THRESHOLD_MS = 1600L
    }
}
