package com.penbridge.tablet.input

import kotlin.math.pow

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
