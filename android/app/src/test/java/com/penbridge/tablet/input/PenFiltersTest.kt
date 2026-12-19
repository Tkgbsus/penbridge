package com.penbridge.tablet.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PenFiltersTest {
    @Test
    fun smoothingStartsFreshAfterReset() {
        val f = OneEuroFilter(1.0, 0.02)
        assertEquals(1.0, f.filter(1.0, 0L), 0.0)
        val next = f.filter(20.0, 10_000_000L)
        assertTrue(next > 1.0 && next < 20.0)
        f.reset()
        assertEquals(45.0, f.filter(45.0, 20_000_000L), 0.0)
    }

    @Test
    fun pressureCurve() {
        val lin = PressureCurve.fromSettings(0, 0f, 1f, 0f)
        assertEquals(0.5f, lin.map(0.5f), 1e-4f)
        val soft = PressureCurve.fromSettings(100, 0f, 1f, 0f)
        assertTrue(soft.map(0.3f) > 0.6f) // soft: light touch already strong
        val firm = PressureCurve.fromSettings(-100, 0f, 1f, 0f)
        assertTrue(firm.map(0.5f) < 0.2f)
        val dz = PressureCurve.fromSettings(0, 0.1f, 0.6f, 0.2f)
        assertEquals(0.2f, dz.map(0.05f), 1e-4f) // dead zone -> minimum output
        assertEquals(1f, dz.map(0.8f), 1e-4f) // saturation
        assertEquals(0.6f, dz.map(0.35f), 1e-4f)
    }
}
