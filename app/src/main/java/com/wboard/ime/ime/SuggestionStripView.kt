package com.wboard.ime.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import com.wboard.ime.R
import com.wboard.ime.prediction.IndonesianPredictionEngine.Suggestion
import com.wboard.ime.ui.KeyboardTheme
import kotlin.math.max

/**
 * Full-width minimalist prediction strip.
 * Clipboard, voice mic, and settings are accessed via key long-presses (?123, Space, ',')
 * to give text predictions maximum horizontal space.
 */
class SuggestionStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onSuggestionClicked(suggestion: Suggestion)
        fun onVoiceClicked()
        fun onVoiceCancelClicked()

        /** Vertical drag on the strip's top edge (per-app height memory). */
        fun onStripHeightDrag(deltaYPx: Float)
    }

    var listener: Listener? = null

    private var theme: KeyboardTheme = KeyboardTheme.LIGHT
    private var suggestions: List<Suggestion> = emptyList()

    // Ellipsized text per (text, width, paint): onDraw re-measures on
    // every frame otherwise. Paint keys are identity-based (Paint does
    // not override equals), and the cache clears on configuration change
    // (font scale/density alter measuring) and when it grows past 512.
    private val ellipsizeCache = mutableMapOf<Triple<String, Int, Paint>, String>()
    private var isPasswordMode: Boolean = false
    private var isIncognitoMode: Boolean = false

    // Voice inline state (active when user holds Spacebar)
    private var voiceActive: Boolean = false
    private var voiceOnDevice: Boolean = false
    private var voicePartialText: String = ""
    private var voiceStatusText: String = ""
    private var voiceRmsLevel: Float = 0f

    // Live-read density (see WBoardKeyboardView): stays correct after
    // display changes without an IME restart.
    private val density: Float
        get() = resources.displayMetrics.density
    private val stripHeightPx: Int
        get() = (42f * density).toInt()

    // Suggestion paging: engine may return more than one screenful.
    private var pageOffset: Int = 0
    private var nextVisible: Boolean = false
    private val visibleIndices = ArrayList<Int>(3)

    // Top-edge height drag.
    private var heightDragActive: Boolean = false
    private var heightDragLastY: Float = 0f
    private val boldTypeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val normalTypeface = Typeface.DEFAULT

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 14.5f * density
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 12.5f * density
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * density
        typeface = boldTypeface
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val chipRects = ArrayList<RectF>(3)
    private val micRect = RectF()
    private val cancelRect = RectF()
    private val nextRect = RectF()
    private val tempRect = RectF()

    init {
        setImportantForAccessibility(1) // View.IMPORTANT_YES
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ellipsizeCache.clear()
        textPaint.textSize = 14.5f * density
        subTextPaint.textSize = 12.5f * density
        badgePaint.textSize = 9.5f * density
        requestLayout()
        invalidate()
    }

    fun applyTheme(newTheme: KeyboardTheme) {
        theme = newTheme
        invalidate()
    }

    fun setSuggestions(list: List<Suggestion>) {
        suggestions = list
        pageOffset = 0
        invalidate()
    }

    private fun cyclePage() {
        if (suggestions.isEmpty()) return
        val pages = (suggestions.size + PAGE_SIZE - 1) / PAGE_SIZE
        if (pages <= 1) {
            pageOffset = 0
            return
        }
        pageOffset = ((pageOffset / PAGE_SIZE) + 1) % pages * PAGE_SIZE
        invalidate()
    }

    fun setPolicyState(passwordMode: Boolean, incognitoMode: Boolean = false) {
        isPasswordMode = passwordMode
        isIncognitoMode = incognitoMode
        invalidate()
    }

    fun setVoiceState(
        active: Boolean,
        onDevice: Boolean = false,
        partialText: String = "",
        statusText: String = ""
    ) {
        voiceActive = active
        voiceOnDevice = onDevice
        voicePartialText = partialText
        voiceStatusText = statusText
        if (!active) voiceRmsLevel = 0f
        invalidate()
    }

    fun updateVoiceRms(level: Float) {
        voiceRmsLevel = (voiceRmsLevel * 0.45f + level * 0.55f).coerceIn(0f, 1f)
        if (voiceActive) invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, stripHeightPx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        bgPaint.color = theme.stripBackground
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        dividerPaint.color = theme.divider
        dividerPaint.strokeWidth = max(1f, density)
        canvas.drawLine(0f, h - 1f, w, h - 1f, dividerPaint)

        if (voiceActive) {
            drawVoiceBar(canvas, w, h)
            return
        }

        if (isPasswordMode) {
            subTextPaint.color = theme.textSecondary
            subTextPaint.textAlign = Paint.Align.LEFT
            val msg = context.getString(R.string.ime_password_shield)
            val y = h / 2f - (subTextPaint.descent() + subTextPaint.ascent()) / 2f
            canvas.drawText("🔒  $msg", 12f * density, y, subTextPaint)
            chipRects.clear()
            visibleIndices.clear()
            nextVisible = false
            return
        }

        if (voiceStatusText.isNotEmpty()) {
            chipRects.clear()
            visibleIndices.clear()
            nextVisible = false
            subTextPaint.color = theme.textSecondary
            subTextPaint.textAlign = Paint.Align.LEFT
            val y = h / 2f - (subTextPaint.descent() + subTextPaint.ascent()) / 2f
            canvas.drawText(ellipsize(voiceStatusText, w - 24f * density, subTextPaint), 12f * density, y, subTextPaint)
            return
        }

        // Full-width prediction chips area (paged: PAGE_SIZE visible,
        // a "›" button cycles to the next page when the engine
        // returned more candidates than fit)
        chipRects.clear()
        visibleIndices.clear()
        val pageCount = if (suggestions.isEmpty()) {
            0
        } else {
            (suggestions.size + PAGE_SIZE - 1) / PAGE_SIZE
        }
        nextVisible = pageCount > 1
        val nextW = if (nextVisible) 36f * density else 0f
        if (nextVisible) {
            nextRect.set(w - 6f * density - nextW, 5f * density, w - 6f * density, h - 5f * density)
        } else {
            nextRect.set(0f, 0f, 0f, 0f)
        }
        val areaLeft = if (isIncognitoMode) 28f * density else 6f * density
        if (isIncognitoMode) {
            subTextPaint.color = theme.accentBg
            subTextPaint.textAlign = Paint.Align.CENTER
            val iy = h / 2f - (subTextPaint.descent() + subTextPaint.ascent()) / 2f
            canvas.drawText("🕵", 15f * density, iy, subTextPaint)
        }
        val areaRight = w - 6f * density - nextW
        val areaWidth = (areaRight - areaLeft).coerceAtLeast(0f)
        if (suggestions.isNotEmpty() && areaWidth > 20f) {
            if (pageOffset >= suggestions.size) pageOffset = 0
            val count = minOf(PAGE_SIZE, suggestions.size - pageOffset)
            val gap = 5f * density
            val chipW = (areaWidth - gap * (count - 1)) / count
            for (i in 0 until count) {
                val left = areaLeft + i * (chipW + gap)
                val rect = RectF(left, 5f * density, left + chipW, h - 5f * density)
                chipRects.add(rect)
                val suggestionIndex = pageOffset + i
                visibleIndices.add(suggestionIndex)

                val item = suggestions[suggestionIndex]
                if (item.isCorrection || item.isActionChip || (i == 0 && item.text.isNotEmpty() && !item.isVerbatim)) {
                    chipPaint.color = if (item.isCorrection || item.isActionChip) theme.chipHighlightBg else theme.keyBg
                    canvas.drawRoundRect(rect, 8f * density, 8f * density, chipPaint)
                }

                // Verbatim (what the user actually typed) stays muted so a
                // real correction candidate stands out next to it.
                textPaint.color = when {
                    item.isCorrection || item.isActionChip -> theme.accentBg
                    item.isVerbatim -> theme.textSecondary
                    else -> theme.textPrimary
                }
                textPaint.typeface = if (item.isCorrection || item.isActionChip) boldTypeface else normalTypeface
                val textY = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
                val clipped = ellipsize(item.text, rect.width() - 12f * density, textPaint)
                canvas.drawText(clipped, rect.centerX(), textY, textPaint)
            }
        }
        if (nextVisible && !nextRect.isEmpty) {
            chipPaint.color = theme.specialKeyBg
            canvas.drawRoundRect(nextRect, 8f * density, 8f * density, chipPaint)
            textPaint.color = theme.textPrimary
            textPaint.typeface = boldTypeface
            val nextY = nextRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText("›", nextRect.centerX(), nextY, textPaint)
        }
    }

    private fun drawVoiceBar(canvas: Canvas, w: Float, h: Float) {
        chipRects.clear()

        val pad = 6f * density
        val btnW = 40f * density
        cancelRect.set(w - pad - btnW, pad, w - pad, h - pad)
        micRect.set(w - pad - btnW * 2 - 4f * density, pad, w - pad - btnW - 4f * density, h - pad)

        // Cancel button
        buttonPaint.color = theme.specialKeyBg
        canvas.drawRoundRect(cancelRect, 8f * density, 8f * density, buttonPaint)
        textPaint.color = theme.textPrimary
        textPaint.typeface = normalTypeface
        val cy = cancelRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText("✕", cancelRect.centerX(), cy, textPaint)

        // Stop/Done mic button
        buttonPaint.color = theme.voiceActiveBg
        canvas.drawRoundRect(micRect, 8f * density, 8f * density, buttonPaint)
        textPaint.color = theme.accentText
        textPaint.typeface = boldTypeface
        canvas.drawText("✓", micRect.centerX(), cy, textPaint)

        val badgeText = if (voiceOnDevice) {
            context.getString(R.string.ime_voice_offline_badge)
        } else {
            "ID"
        }
        val badgeW = if (voiceOnDevice) 46f * density else 26f * density
        tempRect.set(8f * density, 10f * density, 8f * density + badgeW, h - 10f * density)
        chipPaint.color = theme.chipHighlightBg
        canvas.drawRoundRect(tempRect, 6f * density, 6f * density, chipPaint)
        badgePaint.color = theme.accentBg
        val by = tempRect.centerY() - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(badgeText, tempRect.centerX(), by, badgePaint)

        // Animated RMS bars
        val waveLeft = tempRect.right + 8f * density
        wavePaint.color = theme.accentBg
        val bars = 4
        val barW = 3f * density
        val barGap = 3f * density
        val maxBarH = h - 16f * density
        val minBarH = 5f * density
        val factors = floatArrayOf(0.55f, 1.0f, 0.78f, 0.45f)
        for (i in 0 until bars) {
            val bh = minBarH + (maxBarH - minBarH) * (0.15f + voiceRmsLevel * 0.85f) * factors[i]
            val bx = waveLeft + i * (barW + barGap)
            val top = (h - bh) / 2f
            canvas.drawRoundRect(bx, top, bx + barW, top + bh, barW / 2f, barW / 2f, wavePaint)
        }

        val textLeft = waveLeft + bars * (barW + barGap) + 8f * density
        val maxTextW = (micRect.left - textLeft - 8f * density).coerceAtLeast(10f)
        val display = if (voicePartialText.isNotEmpty()) {
            voicePartialText
        } else {
            context.getString(R.string.ime_voice_listening)
        }
        subTextPaint.color = theme.textPrimary
        subTextPaint.textAlign = Paint.Align.LEFT
        val ty = h / 2f - (subTextPaint.descent() + subTextPaint.ascent()) / 2f
        canvas.drawText(ellipsize(display, maxTextW, subTextPaint), textLeft, ty, subTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                heightDragLastY = event.y
                heightDragActive = event.y < HEIGHT_DRAG_ZONE_DP * density
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (heightDragActive) {
                    val dy = event.y - heightDragLastY
                    heightDragLastY = event.y
                    if (dy != 0f) listener?.onStripHeightDrag(dy)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                heightDragActive = false
                val x = event.x
                val y = event.y

                if (voiceActive) {
                    when {
                        cancelRect.contains(x, y) -> listener?.onVoiceCancelClicked()
                        micRect.contains(x, y) -> listener?.onVoiceClicked()
                    }
                    return true
                }

                if (nextVisible && nextRect.contains(x, y)) {
                    cyclePage()
                    return true
                }

                for (i in chipRects.indices) {
                    if (chipRects[i].contains(x, y) && i < visibleIndices.size) {
                        val suggestionIndex = visibleIndices[i]
                        if (suggestionIndex in suggestions.indices) {
                            listener?.onSuggestionClicked(suggestions[suggestionIndex])
                        }
                        return true
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                heightDragActive = false
                return true
            }

            else -> return true
        }
    }

    private fun ellipsize(text: String, maxWidth: Float, paint: Paint): String {
        val key = Triple(text, maxWidth.toInt(), paint)
        ellipsizeCache[key]?.let { return it }
        val result = if (paint.measureText(text) <= maxWidth) {
            text
        } else {
            val suffix = "…"
            val suffixWidth = paint.measureText(suffix)
            // Binary search for the longest fitting prefix (the old
            // decrement loop re-measured quadratically on long words).
            var lo = 0
            var hi = text.length
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (paint.measureText(text, 0, mid) + suffixWidth <= maxWidth) {
                    lo = mid
                } else {
                    hi = mid - 1
                }
            }
            text.substring(0, lo) + suffix
        }
        if (ellipsizeCache.size >= 512) ellipsizeCache.clear()
        ellipsizeCache[key] = result
        return result
    }

    // --- Accessibility -------------------------------------------------
    // Virtual views: visible suggestion chips (ids 0..n), the "more"
    // button (ID_NEXT), and the voice stop/cancel buttons while the
    // voice bar is showing.

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider {
        return object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
                if (virtualViewId < 0) {
                    // Root (host) node: enumerate virtual views as
                    // children so services can discover them.
                    val rootInfo = AccessibilityNodeInfo.obtain(this@SuggestionStripView)
                    if (voiceActive) {
                        rootInfo.addChild(
                            this@SuggestionStripView,
                            SuggestionStripView.ID_VOICE_STOP
                        )
                        rootInfo.addChild(
                            this@SuggestionStripView,
                            SuggestionStripView.ID_VOICE_CANCEL
                        )
                    } else {
                        for (i in chipRects.indices) {
                            rootInfo.addChild(this@SuggestionStripView, i)
                        }
                        if (nextVisible) {
                            rootInfo.addChild(
                                this@SuggestionStripView,
                                SuggestionStripView.ID_NEXT
                            )
                        }
                    }
                    return rootInfo
                }
                val rect: RectF
                val label: String
                when {
                    voiceActive && virtualViewId == SuggestionStripView.ID_VOICE_STOP -> {
                        rect = micRect
                        label = context.getString(R.string.a11y_voice_stop)
                    }
                    voiceActive && virtualViewId == SuggestionStripView.ID_VOICE_CANCEL -> {
                        rect = cancelRect
                        label = context.getString(R.string.a11y_voice_cancel)
                    }
                    !voiceActive && virtualViewId == SuggestionStripView.ID_NEXT && nextVisible -> {
                        rect = nextRect
                        label = context.getString(R.string.a11y_more_suggestions)
                    }
                    !voiceActive && virtualViewId in chipRects.indices -> {
                        rect = chipRects[virtualViewId]
                        val suggestionIndex = visibleIndices.getOrNull(virtualViewId)
                            ?: return null
                        label = suggestions.getOrNull(suggestionIndex)?.text ?: return null
                    }
                    else -> return null
                }
                if (rect.isEmpty) return null
                val info = AccessibilityNodeInfo.obtain(
                    this@SuggestionStripView, virtualViewId
                )
                info.setBoundsInParent(
                    android.graphics.Rect(
                        rect.left.toInt(), rect.top.toInt(),
                        rect.right.toInt(), rect.bottom.toInt()
                    )
                )
                info.className = android.widget.Button::class.java.name
                info.isClickable = true
                info.isEnabled = this@SuggestionStripView.isEnabled
                info.text = label
                info.contentDescription = label
                return info
            }

            override fun findAccessibilityNodeInfosByText(
                text: String?,
                virtualViewId: Int
            ): MutableList<AccessibilityNodeInfo>? {
                val out = ArrayList<AccessibilityNodeInfo>()
                if (!text.isNullOrEmpty() && !voiceActive) {
                    val candidates: List<Int> = if (virtualViewId < 0) {
                        chipRects.indices.toList()
                    } else {
                        listOf(virtualViewId)
                    }
                    for (i in candidates) {
                        val suggestionIndex = visibleIndices.getOrNull(i) ?: continue
                        val suggestionText = suggestions.getOrNull(suggestionIndex)?.text ?: continue
                        if (suggestionText.contains(text, ignoreCase = true)) {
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
                return when {
                    voiceActive && virtualViewId == SuggestionStripView.ID_VOICE_STOP -> {
                        listener?.onVoiceClicked()
                        true
                    }
                    voiceActive && virtualViewId == SuggestionStripView.ID_VOICE_CANCEL -> {
                        listener?.onVoiceCancelClicked()
                        true
                    }
                    !voiceActive && virtualViewId == SuggestionStripView.ID_NEXT -> {
                        cyclePage()
                        true
                    }
                    !voiceActive && virtualViewId in chipRects.indices -> {
                        val suggestionIndex = visibleIndices.getOrNull(virtualViewId)
                        val suggestion = suggestionIndex?.let { suggestions.getOrNull(it) }
                        if (suggestion != null) {
                            listener?.onSuggestionClicked(suggestion)
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
        }
    }

    companion object {
        private const val PAGE_SIZE = 3
        private const val HEIGHT_DRAG_ZONE_DP = 12f
        private const val ID_NEXT = 1000
        private const val ID_VOICE_STOP = 1001
        private const val ID_VOICE_CANCEL = 1002
    }
}
