package com.penbridge.tablet.input

import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import com.penbridge.tablet.protocol.TouchPoint
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The drawing surface. It captures every S Pen sample with the lowest
 * possible latency and turns it into [PenSample]s for the PC:
 *
 *  - unbuffered dispatch: events are delivered as soon as the digitizer
 *    reports them instead of being batched to the display refresh;
 *  - historical (batched) samples are never dropped;
 *  - hover, pressure (with curve), tilt, S Pen button, eraser;
 *  - the spurious HOVER_EXIT Android sends right before a touch-down is
 *    filtered so the PC sees one continuous pen;
 *  - palm rejection: fingers are ignored while the pen is near the screen,
 *    and large contacts (palms) are ignored;
 *  - optional finger gestures (two-finger scroll, pinch zoom, taps).
 */
class PenSurface(context: Context) : View(context) {

    interface Sink {
        fun onPen(s: PenSample)
        fun onTouch(points: List<TouchPoint>)
        fun onKey(keys: String, action: String)
        fun onWheel(dx: Int, dy: Int, mods: Int)
    }

    /** Raw values for the pen test screen. */
    class Debug(
        val toolType: Int, val rawPressure: Float, val outPressure: Float,
        val tiltDeg: Float, val orientationDeg: Float, val tiltX: Int, val tiltY: Int,
        val distance: Float, val buttons: Int, val inRange: Boolean, val contact: Boolean,
        val historySize: Int,
    )

    var sink: Sink? = null
    var debugListener: ((Debug) -> Unit)? = null

    // ---- Settings (set from Prefs by the activity) ----
    var curve = PressureCurve(1f, 0f, 1f, 0f)
    var hoverEnabled = true
    var sideButton = "barrel"
    var fingerMode = "gestures"
    var ghostInk = true
    var showCursor = true
    var twoFingerTap = "ctrl+z"
    var threeFingerTap = "ctrl+shift+z"
    var zoomMods = Proto.MOD_CTRL
    var scrollSpeed = 1f
    /** Pen-as-eraser toggle from the shortcut panel. */
    var eraserToggle = false
    /** Ink fade time in ms; 0 keeps strokes until [clearInk]. */
    var inkFadeMs = 900L
    var smoothing = 0
        set(v) {
            field = v
            if (v > 0) {
                val s = v / 100.0
                val minCutoff = 12.0 * (1 - s) + 0.8 * s
                fx = OneEuroFilter(minCutoff, 0.02)
                fy = OneEuroFilter(minCutoff, 0.02)
            }
        }

    private var fx = OneEuroFilter(5.0, 0.02)
    private var fy = OneEuroFilter(5.0, 0.02)

    // ---- Active area ----
    private var targetAspect = 0f
    private var keepAspect = true
    private val active = RectF()
    private var areaLabel = ""

    fun setTarget(aspect: Float, keep: Boolean, label: String) {
        targetAspect = aspect
        keepAspect = keep
        areaLabel = label
        recomputeActive()
        invalidate()
    }

    private fun recomputeActive() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        if (!keepAspect || targetAspect <= 0f) {
            active.set(0f, 0f, w, h)
            return
        }
        val viewAspect = w / h
        if (targetAspect > viewAspect) {
            val ah = w / targetAspect
            val top = (h - ah) / 2
            active.set(0f, top, w, top + ah)
        } else {
            val aw = h * targetAspect
            val left = (w - aw) / 2
            active.set(left, 0f, left + aw, h)
        }
    }

    // ---- Stats ----
    @Volatile var samplesTotal = 0L
        private set

    // ---- Pen state ----
    private var penInRange = false
    private var penContact = false
    private var penX = 0f
    private var penY = 0f
    private var penP = 0f
    private var lastU = 0
    private var lastV = 0
    private var lastPenEventAt = 0L
    private var keyButtonHeld: String? = null
    private var tiltSupported = false
    private var tiltCheckedDevice = -1
    private val leaveRunnable = Runnable { emitLeave() }

    private val density = resources.displayMetrics.density
    private val palmPx = 24f * resources.displayMetrics.xdpi / 25.4f // contacts wider than ~24 mm

    init {
        isHapticFeedbackEnabled = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= 30) {
            // Deliver touch *and hover* events from the pen without vsync batching.
            requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeActive()
        if (Build.VERSION.SDK_INT >= 29) {
            // Keep edge swipes for the pen instead of the system back gesture.
            val ex = (200 * density).toInt()
            val top = (h - ex) / 2
            val edge = (32 * density).toInt()
            systemGestureExclusionRects = listOf(Rect(0, top, edge, top + ex), Rect(w - edge, top, w, top + ex))
        }
    }

    private fun isPen(tool: Int) = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER

    private fun noteDevice(e: MotionEvent) {
        if (e.deviceId != tiltCheckedDevice) {
            tiltCheckedDevice = e.deviceId
            tiltSupported = e.device?.getMotionRange(MotionEvent.AXIS_TILT) != null
        }
    }

    // ================= Pen: hover =================

    override fun onHoverEvent(e: MotionEvent): Boolean {
        val tool = e.getToolType(0)
        if (!isPen(tool)) return super.onHoverEvent(e)
        noteDevice(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                removeCallbacks(leaveRunnable)
                lastPenEventAt = SystemClock.uptimeMillis()
                if (!hoverEnabled) return true
                for (h in 0 until e.historySize) {
                    emit(
                        e.getHistoricalX(0, h), e.getHistoricalY(0, h), 0f,
                        e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, 0, h),
                        e.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, 0, h),
                        e.getHistoricalAxisValue(MotionEvent.AXIS_DISTANCE, 0, h),
                        true, false, e.buttonState, tool, e.getHistoricalEventTime(h), e.historySize,
                    )
                }
                emit(
                    e.x, e.y, 0f, e.getAxisValue(MotionEvent.AXIS_TILT),
                    e.getAxisValue(MotionEvent.AXIS_ORIENTATION), e.getAxisValue(MotionEvent.AXIS_DISTANCE),
                    true, false, e.buttonState, tool, e.eventTime, e.historySize,
                )
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                // Android sends HOVER_EXIT just before ACTION_DOWN when the pen
                // touches the glass: wait a moment before telling the PC the pen
                // left, and cancel if the touch-down arrives.
                removeCallbacks(leaveRunnable)
                postDelayed(leaveRunnable, 60)
            }
        }
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.pointerCount > 0 && isPen(e.getToolType(0))) {
            val a = e.actionMasked
            if ((a == MotionEvent.ACTION_BUTTON_PRESS || a == MotionEvent.ACTION_BUTTON_RELEASE) && penInRange) {
                // S Pen button pressed/released without moving: resend the state.
                emit(
                    e.x, e.y, if (penContact) e.pressure else 0f, e.getAxisValue(MotionEvent.AXIS_TILT),
                    e.getAxisValue(MotionEvent.AXIS_ORIENTATION), e.getAxisValue(MotionEvent.AXIS_DISTANCE),
                    true, penContact, e.buttonState, e.getToolType(0), e.eventTime, 0,
                )
                return true
            }
        }
        return super.onGenericMotionEvent(e)
    }

    // ================= Pen + fingers: touch =================

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e)

        var penIndex = -1
        for (i in 0 until e.pointerCount) {
            if (isPen(e.getToolType(i))) {
                penIndex = i
                break
            }
        }
        if (penIndex >= 0) handlePenTouch(e, penIndex, action)
        if (penIndex < 0 || e.pointerCount > 1) handleFingers(e, action)
        return true
    }

    private fun handlePenTouch(e: MotionEvent, i: Int, action: Int) {
        noteDevice(e)
        val tool = e.getToolType(i)
        val idx = e.actionIndex
        val isDown = action == MotionEvent.ACTION_DOWN || (action == MotionEvent.ACTION_POINTER_DOWN && idx == i)
        val isUp = (action == MotionEvent.ACTION_UP) ||
            (action == MotionEvent.ACTION_POINTER_UP && idx == i) ||
            action == MotionEvent.ACTION_CANCEL
        lastPenEventAt = SystemClock.uptimeMillis()
        removeCallbacks(leaveRunnable)

        if (isUp) {
            // Pen lifted: it is normally still hovering, so report "in range,
            // no contact". If no hover event follows, the pen really left.
            val hovering = hoverEnabled && action != MotionEvent.ACTION_CANCEL
            emit(
                e.getX(i), e.getY(i), 0f, e.getAxisValue(MotionEvent.AXIS_TILT, i),
                e.getAxisValue(MotionEvent.AXIS_ORIENTATION, i), 0f,
                hovering, false, e.buttonState, tool, e.eventTime, 0,
            )
            if (hovering) postDelayed(leaveRunnable, 150) else emitLeave()
            return
        }
        if (!isDown) {
            for (h in 0 until e.historySize) {
                emit(
                    e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h),
                    e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h),
                    e.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, i, h), 0f,
                    true, true, e.buttonState, tool, e.getHistoricalEventTime(h), e.historySize,
                )
            }
        }
        emit(
            e.getX(i), e.getY(i), e.getPressure(i), e.getAxisValue(MotionEvent.AXIS_TILT, i),
            e.getAxisValue(MotionEvent.AXIS_ORIENTATION, i), 0f,
            true, true, e.buttonState, tool, e.eventTime, e.historySize,
        )
    }

    private fun emit(
        x: Float, y: Float, rawPressure: Float, tilt: Float, orientation: Float, distance: Float,
        inRange: Boolean, contact: Boolean, buttons: Int, tool: Int, timeMs: Long, historySize: Int,
    ) {
        if (!penInRange && inRange) {
            fx.reset(); fy.reset()
        }
        var sx = x
        var sy = y
        if (smoothing > 0 && inRange) {
            val tn = timeMs * 1_000_000L
            sx = fx.filter(x.toDouble(), tn).toFloat()
            sy = fy.filter(y.toDouble(), tn).toFloat()
        }
        val aw = active.width().coerceAtLeast(1f)
        val ah = active.height().coerceAtLeast(1f)
        val u = (((sx - active.left) / aw).coerceIn(0f, 1f) * 65535f).roundToInt()
        val v = (((sy - active.top) / ah).coerceIn(0f, 1f) * 65535f).roundToInt()

        var flags = 0
        if (inRange) flags = flags or Proto.PEN_IN_RANGE
        if (contact) flags = flags or Proto.PEN_CONTACT
        // Samsung reports the S Pen button as STYLUS_PRIMARY (older firmware: SECONDARY).
        val primary = buttons and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
        val secondary = buttons and MotionEvent.BUTTON_STYLUS_SECONDARY != 0
        var eraser = tool == MotionEvent.TOOL_TYPE_ERASER || eraserToggle
        when {
            sideButton == "barrel" && primary -> flags = flags or Proto.PEN_BARREL
            sideButton == "eraser" && primary -> eraser = true
            sideButton.startsWith("key:") -> updateKeyButton(if (inRange) primary else false)
        }
        if (secondary) flags = flags or Proto.PEN_SECONDARY
        if (eraser) flags = flags or Proto.PEN_ERASER

        val out = if (contact) curve.map(rawPressure.coerceIn(0f, 1f)) else 0f
        var tx = 0
        var ty = 0
        if (tiltSupported && inRange) {
            // Android: tilt = angle from perpendicular, orientation = direction the
            // tip points (0 = up). Convert to Windows/HID style tiltX/tiltY.
            val st = sin(tilt)
            val vx = -st * sin(orientation)
            val vy = st * cos(orientation)
            val vz = cos(tilt)
            tx = Math.toDegrees(atan2(vx, vz).toDouble()).roundToInt().coerceIn(-90, 90)
            ty = Math.toDegrees(atan2(vy, vz).toDouble()).roundToInt().coerceIn(-90, 90)
            flags = flags or Proto.PEN_TILT_VALID
        }
        val sample = PenSample(
            flags, u, v, (out * 65535f).roundToInt(), tx, ty,
            ((timeMs * 10) and 0xFFFF).toInt(),
        )
        sink?.onPen(sample)
        samplesTotal++
        debugListener?.invoke(
            Debug(
                tool, rawPressure, out, Math.toDegrees(tilt.toDouble()).toFloat(),
                Math.toDegrees(orientation.toDouble()).toFloat(), tx, ty, distance, buttons,
                inRange, contact, historySize,
            )
        )

        // Local feedback.
        if (contact && ghostInk) addInk(sx, sy, out, !penContact)
        penInRange = inRange
        penContact = contact
        penX = sx
        penY = sy
        penP = out
        lastU = u
        lastV = v
        postInvalidateOnAnimation()
    }

    private fun emitLeave() {
        removeCallbacks(leaveRunnable)
        updateKeyButton(false)
        if (!penInRange && !penContact) return
        var flags = 0
        if (eraserToggle) flags = flags or Proto.PEN_ERASER
        sink?.onPen(PenSample(flags, lastU, lastV, 0, 0, 0, 0))
        penInRange = false
        penContact = false
        debugListener?.invoke(Debug(0, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, false, false, 0))
        postInvalidateOnAnimation()
    }

    /** S Pen button mapped to a keyboard shortcut: hold = key held. */
    private fun updateKeyButton(pressed: Boolean) {
        val combo = if (sideButton.startsWith("key:")) sideButton.substring(4) else null
        val held = keyButtonHeld
        if (pressed && held == null && combo != null) {
            keyButtonHeld = combo
            sink?.onKey(combo, "down")
        } else if (!pressed && held != null) {
            keyButtonHeld = null
            sink?.onKey(held, "up")
        }
    }

    /** Called when the activity goes away: make sure nothing stays pressed. */
    fun releaseAll() {
        emitLeave()
        if (gesture.active && fingerMode == "touch") sink?.onTouch(emptyList())
        gesture.reset()
    }

    // ================= Fingers =================

    private class Gesture {
        var active = false
        var rejected = false
        var startTime = 0L
        var maxFingers = 0
        var moved = false
        var mode = 0 // 0 undecided, 1 scroll, 2 zoom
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
            active = false; rejected = false; maxFingers = 0; moved = false; mode = 0; count = 0
            accX = 0f; accY = 0f; accZoom = 0f; sentTouch = false
        }
    }

    private val gesture = Gesture()

    private fun handleFingers(e: MotionEvent, action: Int) {
        if (fingerMode == "off") return
        val g = gesture
        if (action == MotionEvent.ACTION_DOWN) {
            g.reset()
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
        val penNear = penInRange || SystemClock.uptimeMillis() - lastPenEventAt < 500
        if (!g.rejected && (palm || canceledFlag || penNear || action == MotionEvent.ACTION_CANCEL)) {
            g.rejected = true
            if (g.sentTouch) sink?.onTouch(emptyList())
        }
        val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (g.rejected) {
            if (ended) g.reset()
            return
        }
        g.maxFingers = maxOf(g.maxFingers, fingers.size)

        if (fingerMode == "touch") {
            val pts = fingers.map { i ->
                val u = (((e.getX(i) - active.left) / active.width().coerceAtLeast(1f)).coerceIn(0f, 1f) * 65535).roundToInt()
                val v = (((e.getY(i) - active.top) / active.height().coerceAtLeast(1f)).coerceIn(0f, 1f) * 65535).roundToInt()
                TouchPoint(e.getPointerId(i) % 10, u, v)
            }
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
                val slop = 14 * density
                if (hypot(cx - g.startCx, cy - g.startCy) > slop || abs(ln(dist / g.startDist)) > 0.08f) g.moved = true
                if (g.mode == 0 && g.moved) {
                    g.mode = if (abs(ln(dist / g.startDist)) > 0.12f &&
                        abs(dist - g.startDist) > hypot(cx - g.startCx, cy - g.startCy)
                    ) 2 else 1
                }
                if (g.mode == 1) {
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
                } else if (g.mode == 2) {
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
            if (quick && !g.moved && g.mode == 0) {
                when (g.maxFingers) {
                    2 -> if (twoFingerTap.isNotBlank()) sink?.onKey(twoFingerTap, "tap")
                    3 -> if (threeFingerTap.isNotBlank()) sink?.onKey(threeFingerTap, "tap")
                }
            }
            g.reset()
        }
    }

    // ================= Drawing =================

    private val bgPaint = Color.rgb(11, 12, 14)
    private val areaPaint = Paint().apply { color = Color.rgb(22, 25, 30) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = Color.rgb(58, 63, 71)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(110, 116, 124); textSize = 12 * density
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = Color.rgb(232, 234, 237)
    }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(79, 140, 255) }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.rgb(79, 140, 255)
    }

    // Ink ring buffer.
    private val inkCap = 6000
    private val inkX = FloatArray(inkCap)
    private val inkY = FloatArray(inkCap)
    private val inkP = FloatArray(inkCap)
    private val inkT = LongArray(inkCap)
    private val inkBreak = BooleanArray(inkCap)
    private var inkHead = 0
    private var inkCount = 0

    private fun addInk(x: Float, y: Float, p: Float, newStroke: Boolean) {
        inkX[inkHead] = x; inkY[inkHead] = y; inkP[inkHead] = p
        inkT[inkHead] = SystemClock.uptimeMillis(); inkBreak[inkHead] = newStroke
        inkHead = (inkHead + 1) % inkCap
        if (inkCount < inkCap) inkCount++
    }

    fun clearInk() {
        inkCount = 0
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(bgPaint)
        val r = 10 * density
        c.drawRoundRect(active, r, r, areaPaint)
        c.drawRoundRect(active, r, r, borderPaint)
        if (areaLabel.isNotEmpty()) c.drawText(areaLabel, active.left + 14 * density, active.top + 24 * density, labelPaint)

        val now = SystemClock.uptimeMillis()
        var animating = false
        if (inkCount > 1) {
            val start = (inkHead - inkCount + inkCap) % inkCap
            var prev = start
            var alive = 0
            for (k in 1 until inkCount) {
                val i = (start + k) % inkCap
                val age = now - inkT[i]
                if (!inkBreak[i] && (inkFadeMs == 0L || age < inkFadeMs)) {
                    val alpha = if (inkFadeMs == 0L) 1f else 1f - age.toFloat() / inkFadeMs
                    inkPaint.alpha = (alpha * 220).toInt().coerceIn(0, 255)
                    inkPaint.strokeWidth = (1.2f + 3.5f * inkP[i]) * density
                    c.drawLine(inkX[prev], inkY[prev], inkX[i], inkY[i], inkPaint)
                    alive++
                }
                prev = i
            }
            if (inkFadeMs > 0) {
                if (alive == 0 && now - inkT[(inkHead - 1 + inkCap) % inkCap] > inkFadeMs) inkCount = 0
                else animating = true
            }
        }
        if (showCursor && penInRange) {
            if (penContact) {
                c.drawCircle(penX, penY, (2f + 5f * penP) * density, cursorFill)
            } else {
                c.drawCircle(penX, penY, 6f * density, cursorPaint)
            }
        }
        if (animating) postInvalidateOnAnimation()
    }
}
