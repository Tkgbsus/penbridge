package com.penbridge.tablet

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Small helpers to build the (code-only) UI with a consistent dark style. */
object Ui {
    val BG = Color.rgb(14, 16, 19)
    val CARD = Color.rgb(24, 27, 32)
    val CARD_PRESSED = Color.rgb(40, 45, 54)
    val LINE = Color.rgb(48, 53, 61)
    val TEXT = Color.rgb(232, 234, 237)
    val SUB = Color.rgb(154, 160, 166)
    val ACCENT = Color.rgb(79, 140, 255)
    val OK = Color.rgb(52, 199, 89)
    val WARN = Color.rgb(255, 179, 64)
    val ERR = Color.rgb(255, 99, 99)

    fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()
    fun dp(c: Context, v: Int): Int = dp(c, v.toFloat())

    fun rounded(c: Context, color: Int, radiusDp: Int = 12, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radiusDp).toFloat()
            if (stroke != null) setStroke(dp(c, 1), stroke)
        }

    fun ripple(c: Context, color: Int, radiusDp: Int = 12, stroke: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), rounded(c, color, radiusDp, stroke), null)

    fun text(c: Context, s: CharSequence, sizeSp: Float = 15f, color: Int = TEXT, bold: Boolean = false) =
        TextView(c).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    fun button(c: Context, label: String, primary: Boolean = false, onClick: () -> Unit) =
        TextView(c).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (primary) Color.WHITE else TEXT)
            typeface = Typeface.DEFAULT_BOLD
            background = ripple(c, if (primary) ACCENT else CARD, 12, if (primary) null else LINE)
            val p = dp(c, 14)
            setPadding(p, dp(c, 12), p, dp(c, 12))
            isClickable = true
            setOnClickListener { onClick() }
        }

    fun vertical(c: Context, padDp: Int = 0) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(c, padDp)
        setPadding(p, p, p, p)
    }

    fun horizontal(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

    fun spacer(c: Context, hDp: Int) = View(c).apply { layoutParams = LinearLayout.LayoutParams(1, dp(c, hDp)) }

    fun section(c: Context, title: String) = text(c, title.uppercase(), 12f, ACCENT, true).apply {
        setPadding(dp(c, 4), dp(c, 22), 0, dp(c, 8))
        letterSpacing = 0.08f
    }
}
