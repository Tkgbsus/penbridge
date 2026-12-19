package com.penbridge.tablet.input

import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import com.penbridge.tablet.protocol.TouchPoint
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

/**
 * Feeds synthetic S Pen / finger MotionEvents into PenSurface and checks what
 * would be sent to the PC.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class PenSurfaceTest {
    private lateinit var surface: PenSurface
    private val pens = ArrayList<PenSample>()
    private val keys = ArrayList<String>()
    private val wheels = ArrayList<Triple<Int, Int, Int>>()
    private val touches = ArrayList<List<TouchPoint>>()
    private var t0 = 0L

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        surface = PenSurface(activity)
        surface.sink = object : PenSurface.Sink {
            override fun onPen(s: PenSample) { pens.add(s) }
            override fun onTouch(points: List<TouchPoint>) { touches.add(points) }
            override fun onKey(keys: String, action: String) { this@PenSurfaceTest.keys.add("$keys:$action") }
            override fun onWheel(dx: Int, dy: Int, mods: Int) { wheels.add(Triple(dx, dy, mods)) }
        }
        surface.ghostInk = false
        // Attach to a window (as in the app, so delayed callbacks run) with a
        // fixed 1000x800 px size. PC area 16:9 -> letterboxed 1000x562.5, centered.
        val frame = android.widget.FrameLayout(activity)
        frame.addView(surface, android.widget.FrameLayout.LayoutParams(1000, 800))
        activity.setContentView(frame)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1000, surface.width)
        assertEquals(800, surface.height)
        surface.setTarget(16f / 9f, true, "")
        t0 = SystemClock.uptimeMillis()
    }

    private fun ev(
        action: Int, ptrs: List<Triple<Int, Int, FloatArray>>, buttons: Int = 0, dt: Long = 0,
        source: Int = InputDevice.SOURCE_STYLUS,
    ): MotionEvent {
        // ptrs: (id, toolType, [x, y, pressure, tilt, orientation, touchMajor])
        val props = ptrs.map { (id, tool, _) ->
            MotionEvent.PointerProperties().apply { this.id = id; toolType = tool }
        }.toTypedArray()
        val coords = ptrs.map { (_, _, v) ->
            MotionEvent.PointerCoords().apply {
                x = v[0]; y = v[1]; pressure = v[2]
                setAxisValue(MotionEvent.AXIS_TILT, v.getOrElse(3) { 0f })
                setAxisValue(MotionEvent.AXIS_ORIENTATION, v.getOrElse(4) { 0f })
                touchMajor = v.getOrElse(5) { 10f }
                size = 0.1f
            }
        }.toTypedArray()
        return MotionEvent.obtain(t0, t0 + dt, action, ptrs.size, props, coords, 0, buttons, 1f, 1f, 0, 0, source, 0)
    }

    private fun pen(x: Float, y: Float, p: Float = 0f, tilt: Float = 0f, orient: Float = 0f) =
        listOf(Triple(0, MotionEvent.TOOL_TYPE_STYLUS, floatArrayOf(x, y, p, tilt, orient)))

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun hoverTouchLiftIsOneContinuousPen() {
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(500f, 400f)))
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(510f, 400f)))
        // Android sends HOVER_EXIT right before the touch-down:
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_EXIT, pen(510f, 400f)))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, pen(510f, 400f, 0.5f), source = InputDevice.SOURCE_STYLUS))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, pen(520f, 410f, 1.0f), dt = 4))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, pen(520f, 410f, 0f), dt = 8))
        idle(30)
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(520f, 410f), dt = 12))
        idle(500)

        // No "out of range" sample may appear between hover and touch.
        val firstUp = pens.indexOfFirst { !it.contact && it.inRange && pens.indexOf(it) > 2 }
        for (i in 0 until pens.size) {
            assertTrue("sample $i unexpectedly out of range: ${pens.map { it.flags }}", pens[i].inRange)
        }
        assertEquals(listOf(false, false, true, true, false, false), pens.map { it.contact })
        assertTrue(firstUp > 0)
        // Pressure: linear curve, 0.5 -> ~32768, 1.0 -> 65535.
        assertEquals(32768f, pens[2].pressure.toFloat(), 2f)
        assertEquals(65535, pens[3].pressure)
        // x=500 in a 1000-wide area -> 0.5; y=400: area is 562.5 tall starting at 118.75.
        assertEquals(32768f, pens[0].x.toFloat(), 40f)
        assertEquals(((400 - 118.75) / 562.5 * 65535).toFloat(), pens[0].y.toFloat(), 40f)
    }

    @Test
    fun hoverExitWithoutTouchLeavesRange() {
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(100f, 300f)))
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_EXIT, pen(100f, 300f)))
        idle(200)
        assertEquals(2, pens.size)
        assertFalse(pens.last().inRange)
    }

    @Test
    fun liftAwayAfterTouchLeavesRange() {
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, pen(300f, 300f, 0.4f)))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, pen(300f, 300f, 0f), dt = 5))
        idle(400) // no hover event follows: pen was lifted far away
        assertFalse(pens.last().inRange)
        assertFalse(pens.last().contact)
    }

    @Test
    fun outsideActiveAreaIsClamped() {
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(500f, 10f)))
        assertEquals(0, pens.last().y)
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(1200f, 790f)))
        assertEquals(65535, pens.last().x)
        assertEquals(65535, pens.last().y)
    }

    @Test
    fun sPenButtonBarrelAndKeyModes() {
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(500f, 400f), buttons = MotionEvent.BUTTON_STYLUS_PRIMARY))
        assertTrue(pens.last().flags and Proto.PEN_BARREL != 0)

        surface.sideButton = "key:space"
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(501f, 400f), buttons = MotionEvent.BUTTON_STYLUS_PRIMARY))
        assertTrue(pens.last().flags and Proto.PEN_BARREL == 0)
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(502f, 400f), buttons = 0))
        assertEquals(listOf("space:down", "space:up"), keys)

        surface.sideButton = "eraser"
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(503f, 400f), buttons = MotionEvent.BUTTON_STYLUS_PRIMARY))
        assertTrue(pens.last().flags and Proto.PEN_ERASER != 0)
    }

    @Test
    fun eraserToolIsFlagged() {
        val e = listOf(Triple(0, MotionEvent.TOOL_TYPE_ERASER, floatArrayOf(500f, 400f, 0f)))
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, e))
        assertTrue(pens.last().flags and Proto.PEN_ERASER != 0)
    }

    @Test
    fun historicalSamplesAreNotDropped() {
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, pen(100f, 300f, 0.2f)))
        val move = ev(MotionEvent.ACTION_MOVE, pen(110f, 300f, 0.3f), dt = 2)
        val c = MotionEvent.PointerCoords().apply { x = 120f; y = 300f; pressure = 0.4f }
        move.addBatch(t0 + 4, arrayOf(c), 0)
        val c2 = MotionEvent.PointerCoords().apply { x = 130f; y = 300f; pressure = 0.5f }
        move.addBatch(t0 + 6, arrayOf(c2), 0)
        surface.dispatchTouchEvent(move)
        // DOWN + 2 historical + current
        assertEquals(4, pens.size)
        assertTrue(pens[1].x < pens[2].x && pens[2].x < pens[3].x)
    }

    @Test
    fun fingersIgnoredWhilePenNear_palmRejection() {
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(500f, 400f)))
        val f = { x: Float -> listOf(Triple(1, MotionEvent.TOOL_TYPE_FINGER, floatArrayOf(x, 600f, 1f))) }
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, f(100f), source = InputDevice.SOURCE_TOUCHSCREEN))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, f(300f), dt = 50, source = InputDevice.SOURCE_TOUCHSCREEN))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, f(300f), dt = 100, source = InputDevice.SOURCE_TOUCHSCREEN))
        assertTrue(keys.isEmpty())
        assertTrue(wheels.isEmpty())
        assertEquals(1, pens.size) // only the hover sample
    }

    private fun twoFingers(a: FloatArray, b: FloatArray) = listOf(
        Triple(1, MotionEvent.TOOL_TYPE_FINGER, a), Triple(2, MotionEvent.TOOL_TYPE_FINGER, b),
    )

    private fun pointerAction(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    @Test
    fun twoFingerTapIsUndo() {
        idle(1000)
        val ts = InputDevice.SOURCE_TOUCHSCREEN
        val a = floatArrayOf(300f, 400f, 1f)
        val b = floatArrayOf(400f, 400f, 1f)
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, listOf(Triple(1, MotionEvent.TOOL_TYPE_FINGER, a)), source = ts))
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), twoFingers(a, b), dt = 20, source = ts))
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), twoFingers(a, b), dt = 90, source = ts))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, listOf(Triple(1, MotionEvent.TOOL_TYPE_FINGER, a)), dt = 100, source = ts))
        assertEquals(listOf("ctrl+z:tap"), keys)
        assertTrue(pens.isEmpty())
    }

    @Test
    fun twoFingerDragScrollsAndPinchZooms() {
        idle(1000)
        val ts = InputDevice.SOURCE_TOUCHSCREEN
        var a = floatArrayOf(300f, 300f, 1f)
        var b = floatArrayOf(400f, 300f, 1f)
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, listOf(Triple(1, MotionEvent.TOOL_TYPE_FINGER, a)), source = ts))
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), twoFingers(a, b), dt = 10, source = ts))
        for (i in 1..10) { // drag both fingers down by 200 px
            a = floatArrayOf(300f, 300f + i * 20, 1f); b = floatArrayOf(400f, 300f + i * 20, 1f)
            surface.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, twoFingers(a, b), dt = 10L + i * 8, source = ts))
        }
        assertTrue("expected scroll up (positive dy): $wheels", wheels.isNotEmpty() && wheels.all { it.second > 0 && it.third == 0 })
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_CANCEL, twoFingers(a, b), dt = 200, source = ts))

        wheels.clear()
        a = floatArrayOf(400f, 400f, 1f); b = floatArrayOf(450f, 400f, 1f)
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, listOf(Triple(1, MotionEvent.TOOL_TYPE_FINGER, a)), dt = 300, source = ts))
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), twoFingers(a, b), dt = 310, source = ts))
        for (i in 1..10) { // spread fingers apart: zoom in
            a = floatArrayOf(400f - i * 15, 400f, 1f); b = floatArrayOf(450f + i * 15, 400f, 1f)
            surface.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, twoFingers(a, b), dt = 310L + i * 8, source = ts))
        }
        assertTrue("expected ctrl+wheel up: $wheels", wheels.isNotEmpty() && wheels.all { it.second == 120 && it.third == Proto.MOD_CTRL })
    }

    @Test
    fun penAfterFingerUsesStylusPointer() {
        idle(1000)
        val finger = Triple(1, MotionEvent.TOOL_TYPE_FINGER, floatArrayOf(100f, 700f, 1f))
        val stylus = Triple(2, MotionEvent.TOOL_TYPE_STYLUS, floatArrayOf(600f, 400f, 0.7f))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, listOf(finger), source = InputDevice.SOURCE_TOUCHSCREEN))
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), listOf(finger, stylus), dt = 30))
        assertEquals(1, pens.size)
        assertTrue(pens[0].contact)
        assertEquals((0.6f * 65535), pens[0].x.toFloat(), 40f)
    }

    @Test
    fun tiltIsConvertedToWindowsConvention() {
        // Force tilt support on (Robolectric's fake device has no motion ranges).
        val f = PenSurface::class.java.getDeclaredField("tiltSupported").apply { isAccessible = true }
        val g = PenSurface::class.java.getDeclaredField("tiltCheckedDevice").apply { isAccessible = true }
        g.setInt(surface, 0)
        f.setBoolean(surface, true)
        // Tip pointing left (orientation -90°) = top of the pen leaning right: tiltX > 0.
        val tilt = Math.toRadians(30.0).toFloat()
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(500f, 400f, 0f, tilt, Math.toRadians(-90.0).toFloat())))
        assertEquals(30, pens.last().tiltX)
        assertEquals(0, pens.last().tiltY)
        // Tip pointing up (0°) = top leaning towards the user: tiltY > 0.
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(500f, 400f, 0f, tilt, 0f)))
        assertEquals(0, pens.last().tiltX)
        assertEquals(30, pens.last().tiltY)
        assertTrue(pens.last().flags and Proto.PEN_TILT_VALID != 0)
    }

    @Test
    fun hoverImmediatelyReleasesStationaryFingersEvenWithPenPreviewOff() {
        idle(1000)
        surface.fingers.fingerMode = "touch"
        surface.hoverEnabled = false
        val finger = Triple(1, MotionEvent.TOOL_TYPE_FINGER, floatArrayOf(200f, 300f, 1f))
        val ts = InputDevice.SOURCE_TOUCHSCREEN
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, listOf(finger), source = ts))
        assertEquals(1, touches.single().size)
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_ENTER, pen(100f, 400f)))
        assertTrue(touches.last().isEmpty())
        surface.dispatchGenericMotionEvent(ev(MotionEvent.ACTION_HOVER_MOVE, pen(105f, 400f)))
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, listOf(finger), source = ts))
        assertEquals(2, touches.size)
        assertTrue(pens.isEmpty())
    }

    @Test
    fun nativeContactsKeepDistinctSlotsWhenPointerIdsShareTheLastDigit() {
        idle(1000)
        surface.fingers.fingerMode = "touch"
        val a = Triple(1, MotionEvent.TOOL_TYPE_FINGER, floatArrayOf(100f, 300f, 1f))
        val b = Triple(11, MotionEvent.TOOL_TYPE_FINGER, floatArrayOf(800f, 500f, 1f))
        val ts = InputDevice.SOURCE_TOUCHSCREEN
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, listOf(a), source = ts))
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), listOf(a, b), source = ts))
        val ids = touches.last().map { it.id }
        assertEquals(2, ids.distinct().size)
        assertTrue(ids.all { it in 0 until Proto.MAX_TOUCH_POINTS })
        surface.dispatchTouchEvent(ev(pointerAction(MotionEvent.ACTION_POINTER_UP, 0), listOf(a, b), source = ts))
        assertEquals(ids[1], touches.last().single().id)
        surface.dispatchTouchEvent(ev(MotionEvent.ACTION_CANCEL, listOf(b), source = ts))
        assertTrue(touches.last().isEmpty())
    }
}
