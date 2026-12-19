package com.penbridge.tablet.input

import android.graphics.RectF
import android.os.Build
import android.util.DisplayMetrics
import android.view.MotionEvent
import com.penbridge.tablet.protocol.Proto
import com.penbridge.tablet.protocol.TouchPoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln

/** Tracks a single finger gesture, or sends the full set of native contacts. */
internal class FingerInput(metrics: DisplayMetrics, private val active: RectF) {
    private val density = metrics.density
    private val palmPx = 24f * metrics.xdpi / 25.4f
    private enum class Mode { UNDECIDED, SCROLL, ZOOM }

    var fingerMode = "gestures"
    var twoFingerTap = "ctrl+z"
    var threeFingerTap = "ctrl+shift+z"
    var zoomMods = Proto.MOD_CTRL
    var scrollSpeed = 1f

    private class Gesture {
        var active = false
        var rejected = false
        var startTime = 0L
        var maxFingers = 0
        var moved = false
        var mode = Mode.UNDECIDED
        var count = 0
        var startCx = 0f
        var startCy = 0f
        var startDist = 1f
        var lastCx = 0f
        var lastCy = 0f
        var lastDist = 1f
        var accX = 0f
        var accY = 0f
        var accZoom = 0f
        var sentTouch = false

        fun reset() {
            active = false; rejected = false; maxFingers = 0; moved = false; mode = Mode.UNDECIDED; count = 0
            accX = 0f; accY = 0f; accZoom = 0f; sentTouch = false
        }
    }

    private val gesture = Gesture()

    // Pointer IDs can exceed nine. Allocate stable protocol slots until lift,
    // instead of conflating e.g. Android pointers 1 and 11.
    private val slots = IntArray(Proto.MAX_TOUCH_POINTS) { -1 }

    private fun contacts(e: MotionEvent, fingers: List<Int>): List<TouchPoint> {
        for (slot in slots.indices) {
            if (slots[slot] >= 0 && fingers.none { e.getPointerId(it) == slots[slot] }) slots[slot] = -1
        }
        return fingers.mapNotNull { i ->
            val id = e.getPointerId(i)
            var slot = slots.indexOf(id)
            if (slot < 0) {
                slot = slots.indexOf(-1)
                if (slot < 0) return@mapNotNull null
                slots[slot] = id
            }
            TouchPoint(slot, active.normalizedX(e.getX(i)), active.normalizedY(e.getY(i)))
        }
    }

    fun release(sink: PenSurface.Sink?) {
        if (!gesture.active) return
        if (gesture.sentTouch) sink?.onTouch(emptyList())
        slots.fill(-1)
        gesture.reset()
    }

    fun handle(e: MotionEvent, penNear: Boolean, sink: PenSurface.Sink?) {
        val action = e.actionMasked
        if (fingerMode == "off") return
        val g = gesture
        if (action == MotionEvent.ACTION_DOWN) {
            release(sink)
            g.active = true
            g.startTime = e.eventTime
        }
        if (!g.active) return

        // Collect finger pointers that are (still) down.
        val lifting = if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) e.actionIndex else -1
        val fingers = ArrayList<Int>(5)
        var palm = false
        for (i in 0 until e.pointerCount) {
            if (isPen(e.getToolType(i))) continue
            if (e.getTouchMajor(i) > palmPx) palm = true
            if (i != lifting && action != MotionEvent.ACTION_CANCEL) fingers.add(i)
        }
        val canceledFlag = Build.VERSION.SDK_INT >= 33 && (e.flags and MotionEvent.FLAG_CANCELED) != 0
        if (!g.rejected && (palm || canceledFlag || penNear || action == MotionEvent.ACTION_CANCEL)) {
            g.rejected = true
            if (g.sentTouch) sink?.onTouch(emptyList())
            slots.fill(-1)
            g.sentTouch = false
        }
        val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (g.rejected) {
            if (ended) g.reset()
            return
        }
        g.maxFingers = maxOf(g.maxFingers, fingers.size)

        if (fingerMode == "touch") {
            val pts = contacts(e, fingers)
            sink?.onTouch(pts)
            g.sentTouch = pts.isNotEmpty()
            if (ended) g.reset()
            return
        }

        // ---- Gestures ----
        if (fingers.size >= 2) {
            val a = fingers[0]
            val b = fingers[1]
            val cx = (e.getX(a) + e.getX(b)) / 2
            val cy = (e.getY(a) + e.getY(b)) / 2
            val dist = hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b)).coerceAtLeast(1f)
            if (fingers.size != g.count) {
                // Finger added/removed: new baseline, no jump.
                if (g.count < 2) {
                    g.startCx = cx; g.startCy = cy; g.startDist = dist
                }
                g.lastCx = cx; g.lastCy = cy; g.lastDist = dist
            } else {
                val travel = hypot(cx - g.startCx, cy - g.startCy)
                val scaling = abs(ln(dist / g.startDist)) > 0.08f
                if (travel > 14 * density || scaling) g.moved = true
                if (g.mode == Mode.UNDECIDED && g.moved) {
                    g.mode = if (scaling && abs(dist - g.startDist) > travel) Mode.ZOOM else Mode.SCROLL
                }
                if (g.mode == Mode.SCROLL) {
                    val k = 120f / (50f * density) * scrollSpeed
                    g.accX += -(cx - g.lastCx) * k
                    g.accY += (cy - g.lastCy) * k
                    val sx = g.accX.toInt() / 20 * 20
                    val sy = g.accY.toInt() / 20 * 20
                    if (sx != 0 || sy != 0) {
                        sink?.onWheel(sx, sy, 0)
                        g.accX -= sx
                        g.accY -= sy
                    }
                } else if (g.mode == Mode.ZOOM) {
                    g.accZoom += ln(dist / g.lastDist)
                    val step = 0.14f
                    while (g.accZoom >= step) {
                        sink?.onWheel(0, 120, zoomMods); g.accZoom -= step
                    }
                    while (g.accZoom <= -step) {
                        sink?.onWheel(0, -120, zoomMods); g.accZoom += step
                    }
                }
                g.lastCx = cx; g.lastCy = cy; g.lastDist = dist
            }
        }
        g.count = fingers.size

        if (ended) {
            val quick = e.eventTime - g.startTime < 300
            if (quick && !g.moved && g.mode == Mode.UNDECIDED) {
                when (g.maxFingers) {
                    2 -> if (twoFingerTap.isNotBlank()) sink?.onKey(twoFingerTap, "tap")
                    3 -> if (threeFingerTap.isNotBlank()) sink?.onKey(threeFingerTap, "tap")
                }
            }
            g.reset()
        }
    }
}
