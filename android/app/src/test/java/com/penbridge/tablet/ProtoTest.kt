package com.penbridge.tablet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same golden vectors as server/protocol/protocol_test.go. */
class ProtoTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun penPacketMatchesServer() {
        val s = PenSample(
            Proto.PEN_IN_RANGE or Proto.PEN_CONTACT or Proto.PEN_TILT_VALID,
            0x1234, 0xABCD, 0x8000, -30, 45, 0x0102,
        )
        assertEquals("5042010104030201050000000123003412cdab0080e22d0201", hex(Proto.penPacket(0x01020304, 5, listOf(s))))
    }

    @Test
    fun touchPacketMatchesServer() {
        val pts = listOf(TouchPoint(1, 0x1234, 0x5678), TouchPoint(2, 0x0001, 0xFFFF))
        assertEquals("504201020403020106000000020134127856020100ffff", hex(Proto.touchPacket(0x01020304, 6, pts)))
    }

    @Test
    fun wheelAndFrameMatchServer() {
        assertEquals("88fff00001", hex(Proto.wheel(-120, 240, Proto.MOD_CTRL)))
        assertEquals("03000000056162", hex(Proto.frame(Proto.MSG_KEY, "ab".toByteArray())))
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
