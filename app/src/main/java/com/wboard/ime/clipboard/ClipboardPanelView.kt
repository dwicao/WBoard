package com.wboard.ime.clipboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wboard.ime.R
import com.wboard.ime.ui.KeyboardTheme

/**
 * Lightweight, themed clipboard panel rendered inside the keyboard frame at the exact same
 * height as WBoardKeyboardView so opening/closing clipboard causes zero layout jump.
 */
class ClipboardPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    interface Listener {
        fun onClipSelected(text: String)
        fun onClipDelete(text: String)
        fun onClipPinToggle(text: String)
        fun onClipboardClearAll()
        fun onClipboardClose()
        fun onOpenTextEdit()
        fun onToggleIncognito()
    }

    var listener: Listener? = null

    private var theme: KeyboardTheme = KeyboardTheme.LIGHT
    private var targetHeightPx: Int = 0
    private var clips: List<ClipboardHistoryStore.Item> = emptyList()

    private val density: Float
        get() = resources.displayMetrics.density
    private val titleView: TextView
    private val incognitoButton: Button
    private val textEditButton: Button
    private val clearButton: Button
    private val closeButton: Button
    private val listContainer: LinearLayout
    private val emptyView: TextView
    private var incognitoActive: Boolean = false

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
            text = context.getString(R.string.clipboard_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }

        incognitoButton = Button(context).apply {
            text = "🕵"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            contentDescription = context.getString(R.string.a11y_incognito_toggle)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding((9 * density).toInt(), (4 * density).toInt(), (9 * density).toInt(), (4 * density).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6 * density).toInt()
            }
            setOnClickListener { listener?.onToggleIncognito() }
        }

        textEditButton = Button(context).apply {
            text = "✎"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            contentDescription = context.getString(R.string.text_edit_title)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6 * density).toInt()
            }
            setOnClickListener { listener?.onOpenTextEdit() }
        }

        clearButton = Button(context).apply {
            text = context.getString(R.string.clipboard_clear)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            minHeight = 0
            minimumHeight = 0
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            setOnClickListener { listener?.onClipboardClearAll() }
        }

        closeButton = Button(context).apply {
            text = "ABC"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, Typeface.BOLD)
            minHeight = 0
            minimumHeight = 0
            setPadding((12 * density).toInt(), (4 * density).toInt(), (12 * density).toInt(), (4 * density).toInt())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = (6 * density).toInt()
            }
            setOnClickListener { listener?.onClipboardClose() }
        }

        header.addView(titleView)
        header.addView(incognitoButton)
        header.addView(textEditButton)
        header.addView(clearButton)
        header.addView(closeButton)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        emptyView = TextView(context).apply {
            text = context.getString(R.string.clipboard_empty)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, (24 * density).toInt(), 0, (24 * density).toInt())
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(
                listContainer,
                ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setTargetHeightPx(heightPx: Int) {
        if (heightPx > 0 && targetHeightPx != heightPx) {
            targetHeightPx = heightPx
            requestLayout()
        }
    }

    fun setIncognitoState(active: Boolean) {
        incognitoActive = active
        incognitoButton.setTextColor(if (active) theme.accentText else theme.textSecondary)
        incognitoButton.background = roundedBg(if (active) theme.accentBg else theme.specialKeyBg, 8f)
    }

    fun applyTheme(newTheme: KeyboardTheme) {
        theme = newTheme
        setBackgroundColor(theme.background)
        titleView.setTextColor(theme.textPrimary)

        setIncognitoState(incognitoActive)

        textEditButton.setTextColor(theme.textPrimary)
        textEditButton.background = roundedBg(theme.specialKeyBg, 8f)

        clearButton.setTextColor(theme.textSecondary)
        clearButton.background = roundedBg(theme.specialKeyBg, 8f)

        closeButton.setTextColor(theme.accentText)
        closeButton.background = roundedBg(theme.accentBg, 8f)

        emptyView.setTextColor(theme.textSecondary)
        rebuildList()
    }

    fun setClips(items: List<ClipboardHistoryStore.Item>) {
        clips = items
        rebuildList()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rows are rebuilt with the live density on the next applyTheme.
        rebuildList()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hSpec = if (targetHeightPx > 0) {
            MeasureSpec.makeMeasureSpec(targetHeightPx, MeasureSpec.EXACTLY)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, hSpec)
    }

    private fun rebuildList() {
        listContainer.removeAllViews()
        if (clips.isEmpty()) {
            listContainer.addView(emptyView)
            return
        }

        val itemPadH = (10 * density).toInt()
        val itemPadV = (8 * density).toInt()
        val gap = (6 * density).toInt()

        for (item in clips) {
            val clip = item.text
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(theme.keyBg, 9f)
                setPadding(itemPadH, itemPadV, (6 * density).toInt(), itemPadV)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                }
                setImportantForAccessibility(1) // View.IMPORTANT_YES
            }

            val text = TextView(context).apply {
                this.text = clip.replace('\n', ' ')
                contentDescription = clip.replace('\n', ' ')
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { listener?.onClipSelected(clip) }
            }

            val pin = TextView(context).apply {
                this.text = if (item.isPinned) "📌" else "📍"
                gravity = Gravity.CENTER
                contentDescription = context.getString(
                    if (item.isPinned) R.string.a11y_clip_unpin else R.string.a11y_clip_pin
                )
                setTextColor(if (item.isPinned) theme.accentBg else theme.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding((8 * density).toInt(), (4 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
                setOnClickListener { listener?.onClipPinToggle(clip) }
            }

            val del = TextView(context).apply {
                this.text = "✕"
                gravity = Gravity.CENTER
                contentDescription = context.getString(R.string.a11y_clip_delete)
                setTextColor(theme.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding((10 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
                setOnClickListener { listener?.onClipDelete(clip) }
            }

            row.setOnClickListener { listener?.onClipSelected(clip) }
            row.addView(text)
            row.addView(pin)
            row.addView(del)
            listContainer.addView(row)
        }
    }

    private fun roundedBg(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(color)
        }
}
