package com.penbridge.tablet.input

import android.graphics.RectF
import android.view.MotionEvent
import kotlin.math.roundToInt

internal fun isPen(tool: Int) = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER

// Both tools use the same normalized active area, including its clamped edges.
internal fun RectF.normalizedX(x: Float) = normalize(x - left, width())
internal fun RectF.normalizedY(y: Float) = normalize(y - top, height())

private fun normalize(distance: Float, span: Float): Int =
    ((distance / span.coerceAtLeast(1f)).coerceIn(0f, 1f) * 65535).roundToInt()
