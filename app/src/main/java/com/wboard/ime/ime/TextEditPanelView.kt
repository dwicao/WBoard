package com.wboard.ime.ime

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.wboard.ime.R
import com.wboard.ime.ui.KeyboardTheme

/**
 * Lightweight text-editing panel matching WBoardKeyboardView height:
 * directional cursor arrows, Home/End, Select toggle, Select All,
 * Copy, Cut, and Paste.
 */
class TextEditPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class Action {
        LEFT, RIGHT, UP, DOWN, HOME, END,
        TOGGLE_SELECT, SELECT_ALL, COPY, CUT, PASTE, CLOSE
    }

    interface Listener {
        fun onTextEditAction(action: Action)
    }

    var listener: Listener? = null

    private var theme: KeyboardTheme = KeyboardTheme.LIGHT
    private var targetHeightPx: Int = 0
    private var selecting: Boolean = false

    private val density: Float
        get() = resources.displayMetrics.density

    private val titleView: TextView
    private val selectButton: Button
    private val closeButton: Button
    private val themedButtons = ArrayList<Pair<Button, Boolean>>(12)

    init {
        orientation = VERTICAL
        val pad = (8 * density).toInt()
        setPadding(pad, (6 * density).toInt(), pad, pad)

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * density).toInt(), 0, (4 * density).toInt(), (6 * density).toInt())
        }
        titleView = TextView(context).apply {
            text = context.getString(R.string.text_edit_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        closeButton = makeButton("ABC", isAccent = true) { listener?.onTextEditAction(Action.CLOSE) }
        header.addView(titleView)
        header.addView(closeButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val row1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        row1.addView(makeGridButton("Home") { listener?.onTextEditAction(Action.HOME) }, gridParams())
        row1.addView(makeGridButton("↑") { listener?.onTextEditAction(Action.UP) }, gridParams())
        row1.addView(makeGridButton("End") { listener?.onTextEditAction(Action.END) }, gridParams())
        row1.addView(makeGridButton(context.getString(R.string.text_edit_all)) { listener?.onTextEditAction(Action.SELECT_ALL) }, gridParams())
        addView(row1, rowParams())

        val row2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        row2.addView(makeGridButton("←") { listener?.onTextEditAction(Action.LEFT) }, gridParams())
        selectButton = makeGridButton(context.getString(R.string.text_edit_select)) {
            listener?.onTextEditAction(Action.TOGGLE_SELECT)
        }
        row2.addView(selectButton, gridParams())
        row2.addView(makeGridButton("→") { listener?.onTextEditAction(Action.RIGHT) }, gridParams())
        row2.addView(makeGridButton("↓") { listener?.onTextEditAction(Action.DOWN) }, gridParams())
        addView(row2, rowParams())

        val row3 = LinearLayout(context).apply { orientation = HORIZONTAL }
        row3.addView(makeGridButton(context.getString(R.string.text_edit_copy)) { listener?.onTextEditAction(Action.COPY) }, gridParams())
        row3.addView(makeGridButton(context.getString(R.string.text_edit_cut)) { listener?.onTextEditAction(Action.CUT) }, gridParams())
        row3.addView(makeGridButton(context.getString(R.string.text_edit_paste)) { listener?.onTextEditAction(Action.PASTE) }, gridParams())
        addView(row3, rowParams())
    }

    private fun rowParams(): LayoutParams =
        LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = (5 * density).toInt()
        }

    private fun gridParams(): LayoutParams =
        LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            val m = (3 * density).toInt()
            setMargins(m, 0, m, 0)
        }

    private fun makeButton(label: String, isAccent: Boolean, onClick: () -> Unit): Button {
        val btn = Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, if (isAccent) Typeface.BOLD else Typeface.NORMAL)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding((12 * density).toInt(), (4 * density).toInt(), (12 * density).toInt(), (4 * density).toInt())
            setOnClickListener { onClick() }
        }
        themedButtons.add(btn to isAccent)
        return btn
    }

    private fun makeGridButton(label: String, onClick: () -> Unit): Button {
        val btn = Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }
        themedButtons.add(btn to false)
        return btn
    }

    fun setTargetHeightPx(heightPx: Int) {
        if (heightPx > 0 && targetHeightPx != heightPx) {
            targetHeightPx = heightPx
            requestLayout()
        }
    }

    fun setSelecting(active: Boolean) {
        selecting = active
        applyTheme(theme)
    }

    fun applyTheme(newTheme: KeyboardTheme) {
        theme = newTheme
        setBackgroundColor(theme.background)
        titleView.setTextColor(theme.textPrimary)
        for ((btn, isAccent) in themedButtons) {
            val highlight = isAccent || (btn === selectButton && selecting)
            btn.setTextColor(if (highlight) theme.accentText else theme.textPrimary)
            btn.background = roundedBg(if (highlight) theme.accentBg else theme.keyBg, 8f)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hSpec = if (targetHeightPx > 0) {
            MeasureSpec.makeMeasureSpec(targetHeightPx, MeasureSpec.EXACTLY)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, hSpec)
    }

    private fun roundedBg(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(color)
        }
}
