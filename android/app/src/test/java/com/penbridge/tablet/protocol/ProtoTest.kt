package com.penbridge.tablet.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test

/** Same golden vectors as server/protocol/protocol_test.go. */
class ProtoTest {
    private fun golden(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/$name.hex")).bufferedReader().use { it.readText().trim() }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun penPacketMatchesServer() {
        val s = PenSample(
            Proto.PEN_IN_RANGE or Proto.PEN_CONTACT or Proto.PEN_TILT_VALID,
            0x1234, 0xABCD, 0x8000, -30, 45, 0x0102,
        )
        assertEquals(golden("pen"), hex(Proto.penPacket(0x01020304, 5, listOf(s))))
    }

    @Test
    fun touchPacketMatchesServer() {
        val pts = listOf(TouchPoint(1, 0x1234, 0x5678), TouchPoint(2, 0x0001, 0xFFFF))
        assertEquals(golden("touch"), hex(Proto.touchPacket(0x01020304, 6, pts)))
    }

    @Test
    fun wheelAndFrameMatchServer() {
        assertEquals(golden("wheel"), hex(Proto.wheel(-120, 240, Proto.MOD_CTRL)))
        assertEquals(golden("frame"), hex(Proto.frame(Proto.MSG_KEY, "ab".toByteArray())))
    }

    @Test
    fun frameRoundTripAndInvalidLength() {
        val bytes = "ab".toByteArray()
        val (type, payload) = Proto.readFrame(Proto.frame(Proto.MSG_KEY, bytes).inputStream().data())
        assertEquals(Proto.MSG_KEY, type)
        assertArrayEquals(bytes, payload)
        for (size in listOf(0, -1, Proto.MAX_FRAME + 1)) {
            val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(size).array()
            assertThrows(IOException::class.java) { Proto.readFrame(header.inputStream().data()) }
        }
        assertThrows(EOFException::class.java) {
            Proto.readFrame(Proto.frame(Proto.MSG_KEY, bytes).dropLast(1).toByteArray().inputStream().data())
        }
    }

    private fun InputStream.data() = DataInputStream(this)
}
