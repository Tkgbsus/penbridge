package com.penbridge.tablet

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/** Wire protocol constants; must match server/protocol/protocol.go. */
object Proto {
    const val VERSION = 1
    const val PORT = 47800
    const val DISCOVERY_PORT = 47801
    const val DISCOVERY_QUERY = "PENBRIDGE?1"
    const val DISCOVERY_REPLY = "PENBRIDGE!1"

    const val MSG_HELLO = 0x01
    const val MSG_WELCOME = 0x02
    const val MSG_REJECT = 0x03
    const val MSG_CONFIG = 0x04
    const val MSG_KEY = 0x05
    const val MSG_PING = 0x06
    const val MSG_PONG = 0x07
    const val MSG_STREAM = 0x08
    const val MSG_INFO = 0x09
    const val MSG_WHEEL = 0x0A
    const val MSG_BYE = 0x0B

    const val KIND_PEN = 1
    const val KIND_TOUCH = 2

    const val PEN_IN_RANGE = 1
    const val PEN_CONTACT = 2
    const val PEN_BARREL = 4
    const val PEN_ERASER = 8
    const val PEN_SECONDARY = 16
    const val PEN_TILT_VALID = 32

    const val MOD_CTRL = 1
    const val MOD_SHIFT = 2
    const val MOD_ALT = 4
    const val MOD_META = 8

    const val HEADER = 12
    const val PEN_SAMPLE = 12
    const val TOUCH_POINT = 5
    const val MAX_PEN_SAMPLES = 64

    fun frame(type: Int, payload: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(1 + payload.size)
        b.put(type.toByte())
        b.put(payload)
        return b.array()
    }

    private fun header(b: ByteBuffer, kind: Int, session: Int, seq: Int) {
        b.put('P'.code.toByte()).put('B'.code.toByte()).put(VERSION.toByte()).put(kind.toByte())
        b.putInt(session).putInt(seq)
    }

    fun penPacket(session: Int, seq: Int, samples: List<PenSample>): ByteArray {
        val n = samples.size.coerceAtMost(MAX_PEN_SAMPLES)
        val b = ByteBuffer.allocate(HEADER + 1 + n * PEN_SAMPLE).order(ByteOrder.LITTLE_ENDIAN)
        header(b, KIND_PEN, session, seq)
        b.put(n.toByte())
        // Keep the most recent samples if there are too many.
        for (i in samples.size - n until samples.size) {
            val s = samples[i]
            b.put(s.flags.toByte())
            b.put(0)
            b.putShort(s.x.toShort())
            b.putShort(s.y.toShort())
            b.putShort(s.pressure.toShort())
            b.put(s.tiltX.toByte())
            b.put(s.tiltY.toByte())
            b.putShort(s.time.toShort())
        }
        return b.array()
    }

    fun touchPacket(session: Int, seq: Int, points: List<TouchPoint>): ByteArray {
        val n = points.size.coerceAtMost(10)
        val b = ByteBuffer.allocate(HEADER + 1 + n * TOUCH_POINT).order(ByteOrder.LITTLE_ENDIAN)
        header(b, KIND_TOUCH, session, seq)
        b.put(n.toByte())
        for (i in 0 until n) {
            val p = points[i]
            b.put(p.id.toByte())
            b.putShort(p.x.toShort())
            b.putShort(p.y.toShort())
        }
        return b.array()
    }

    fun wheel(dx: Int, dy: Int, mods: Int): ByteArray {
        val b = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(dx.coerceIn(-32768, 32767).toShort())
        b.putShort(dy.coerceIn(-32768, 32767).toShort())
        b.put(mods.toByte())
        return b.array()
    }
}

/** One stylus sample, already normalized to the active area (0..65535). */
class PenSample(
    @JvmField val flags: Int,
    @JvmField val x: Int,
    @JvmField val y: Int,
    @JvmField val pressure: Int,
    @JvmField val tiltX: Int,
    @JvmField val tiltY: Int,
    @JvmField val time: Int,
) {
    val inRange get() = flags and Proto.PEN_IN_RANGE != 0
    val contact get() = flags and Proto.PEN_CONTACT != 0
}

class TouchPoint(@JvmField val id: Int, @JvmField val x: Int, @JvmField val y: Int)

/**
 * Maps raw stylus pressure (0..1) to output pressure (0..1):
 * dead zone [inMin], saturation [inMax], gamma curve, minimum output [outMin].
 */
class PressureCurve(val gamma: Float, val inMin: Float, val inMax: Float, val outMin: Float) {
    fun map(raw: Float): Float {
        val t = ((raw - inMin) / (inMax - inMin).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
        val c = if (gamma == 1f) t else t.pow(gamma)
        return outMin + (1f - outMin) * c
    }

    companion object {
        /** softness -100 (firm, gamma 3) .. +100 (soft, gamma 1/3). */
        fun gammaFor(softness: Int): Float = 3f.pow(-softness / 100f)

        fun fromSettings(softness: Int, inMin: Float, inMax: Float, outMin: Float) =
            PressureCurve(gammaFor(softness), inMin, inMax.coerceAtLeast(inMin + 0.05f), outMin)
    }
}

/**
 * One Euro filter (Casiez et al.): strong smoothing when the pen moves slowly,
 * almost none when it moves fast, so it reduces jitter without adding lag to
 * quick strokes.
 */
class OneEuroFilter(private val minCutoff: Double, private val beta: Double, private val dCutoff: Double = 1.0) {
    private var xPrev = 0.0
    private var dxPrev = 0.0
    private var tPrev = -1L

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2 * Math.PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }

    fun reset() {
        tPrev = -1
    }

    fun filter(x: Double, tNanos: Long): Double {
        if (tPrev < 0) {
            tPrev = tNanos; xPrev = x; dxPrev = 0.0
            return x
        }
        val dt = ((tNanos - tPrev) / 1e9).coerceAtLeast(1e-4)
        tPrev = tNanos
        val dx = (x - xPrev) / dt
        val aD = alpha(dCutoff, dt)
        dxPrev += aD * (dx - dxPrev)
        val cutoff = minCutoff + beta * kotlin.math.abs(dxPrev)
        val a = alpha(cutoff, dt)
        xPrev += a * (x - xPrev)
        return xPrev
    }
}
