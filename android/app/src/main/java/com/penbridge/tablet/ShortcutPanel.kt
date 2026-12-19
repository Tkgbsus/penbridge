package com.penbridge.tablet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Column of customizable shortcut buttons, usable with a finger of the other
 * hand while drawing with the pen (multi-touch: holding "Space" while drawing
 * works).
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ShortcutPanel(
    context: Context,
    private val onAction: (Shortcut, String) -> Unit,
    private val onEdit: (Int) -> Unit,
    private val onAdd: () -> Unit,
) : ScrollView(context) {

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = Ui.dp(context, 6)
        setPadding(p, p, p, p)
    }
    private var items: List<Shortcut> = emptyList()
    private val active = HashSet<Int>()
    private val buttons = ArrayList<TextView>()
    var editMode = false
        private set

    init {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        setBackgroundColor(Color.rgb(16, 18, 22))
        addView(column)
    }

    fun setShortcuts(list: List<Shortcut>) {
        releaseAll()
        // The editor mutates its list in place. Keep the keys we actually pressed.
        items = list.toList()
        rebuild()
    }

    /** Releases toggles/holds (e.g. when the activity stops). */
    fun releaseAll() {
        for (i in active.toList()) {
            onAction(items[i], "up")
        }
        active.clear()
        refreshStates()
    }

    fun setToggled(keys: String, on: Boolean) {
        val i = items.indexOfFirst { it.keys == keys }
        if (i < 0) return
        if (on) active.add(i) else active.remove(i)
        refreshStates()
    }

    private fun refreshStates() {
        buttons.forEachIndexed { i, b ->
            val on = i in active
            b.background = Ui.rounded(context, if (on) Ui.ACCENT else Ui.CARD, 10, if (on) null else Ui.LINE)
            b.setTextColor(if (on) Color.WHITE else Ui.TEXT)
        }
    }

    private fun rebuild() {
        column.removeAllViews()
        buttons.clear()
        val c = context
        items.forEachIndexed { i, s ->
            val b = TextView(c).apply {
                text = s.label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 2
                setPadding(Ui.dp(c, 4), 0, Ui.dp(c, 4), 0)
            }
            b.setOnTouchListener { v, e -> handleTouch(i, v as TextView, e) }
            column.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 54)).apply {
                bottomMargin = Ui.dp(c, 6)
            })
            buttons.add(b)
        }
        val edit = TextView(c).apply {
            text = if (editMode) "Fine" else "✎"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (editMode) 13f else 18f)
            setTextColor(Ui.SUB)
            background = Ui.ripple(c, Color.rgb(16, 18, 22), 10, Ui.LINE)
            setOnClickListener {
                if (!editMode) releaseAll()
                editMode = !editMode
                rebuild()
            }
        }
        if (editMode) {
            val add = TextView(c).apply {
                text = "+"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(Ui.ACCENT)
                background = Ui.ripple(c, Color.rgb(16, 18, 22), 10, Ui.ACCENT)
                setOnClickListener { onAdd() }
            }
            column.addView(add, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 44)).apply {
                bottomMargin = Ui.dp(c, 6)
            })
        }
        column.addView(edit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 40)))
        refreshStates()
        if (editMode) buttons.forEach { it.setTextColor(Ui.WARN) }
    }

    private fun handleTouch(i: Int, v: TextView, e: MotionEvent): Boolean {
        val s = items.getOrNull(i) ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (editMode) return true
                v.background = Ui.rounded(context, Ui.CARD_PRESSED, 10, Ui.ACCENT)
                if (s.mode == "hold") {
                    // Don't let the scroll view steal a held key (e.g. Space while panning).
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    if (active.add(i)) onAction(s, "down")
                }
            }
            MotionEvent.ACTION_UP -> {
                val inside = e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                if (editMode) {
                    if (inside) onEdit(i)
                    return true
                }
                when (s.mode) {
                    "hold" -> if (active.remove(i)) onAction(s, "up")
                    "toggle" -> if (inside) {
                        val on = active.add(i) || run { active.remove(i); false }
                        onAction(s, if (on) "down" else "up")
                    }
                    else -> if (inside) onAction(s, "tap")
                }
                refreshStates()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!editMode && s.mode == "hold" && active.remove(i)) onAction(s, "up")
                refreshStates()
            }
        }
        return true
    }
}
