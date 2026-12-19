package com.penbridge.tablet.protocol

import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder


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
    const val MAX_TOUCH_POINTS = 10
    const val MAX_FRAME = 1 shl 20

    fun readFrame(input: DataInputStream): Pair<Int, ByteArray> {
        val n = Integer.reverseBytes(input.readInt())
        if (n !in 1..MAX_FRAME) throw IOException("Frame non valido")
        val type = input.readUnsignedByte()
        val payload = ByteArray(n - 1)
        input.readFully(payload)
        return type to payload
    }

    fun frame(type: Int, payload: ByteArray): ByteArray {
        require(payload.size < MAX_FRAME)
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
        require(samples.isNotEmpty())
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
        val n = points.size.coerceAtMost(MAX_TOUCH_POINTS)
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

/** Events accepted by the sender. PenSample can be queued without a wrapper. */
sealed interface Outgoing
class ControlFrame(val type: Int, val payload: ByteArray) : Outgoing
class TouchList(val points: List<TouchPoint>) : Outgoing

/** One stylus sample, already normalized to the active area (0..65535). */
class PenSample(
    @JvmField val flags: Int,
    @JvmField val x: Int,
    @JvmField val y: Int,
    @JvmField val pressure: Int,
    @JvmField val tiltX: Int,
    @JvmField val tiltY: Int,
    @JvmField val time: Int,
) : Outgoing {
    val inRange get() = flags and Proto.PEN_IN_RANGE != 0
    val contact get() = flags and Proto.PEN_CONTACT != 0
}

class TouchPoint(@JvmField val id: Int, @JvmField val x: Int, @JvmField val y: Int)
