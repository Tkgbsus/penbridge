package com.penbridge.tablet.network

import com.penbridge.tablet.protocol.ControlFrame
import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InputSenderTest {
    @Test
    fun failedDatagramFallsBackWithoutLosingOrReorderingInput() {
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { server ->
            Socket(loopback, server.localPort).use { client ->
                server.accept().use { peer ->
                    peer.soTimeout = 3000
                    val input = DataInputStream(peer.getInputStream())
                    val udp = DatagramSocket()
                    udp.connect(loopback, server.localPort)
                    udp.close()
                    val fallbacks = AtomicInteger()
                    val sender = InputSender(client, udp, 42) { fallbacks.incrementAndGet() }
                    val pen = PenSample(0, 10, 20, 0, 0, 0, 0)
                    val key = "test".toByteArray()
                    sender.offer(pen)
                    sender.offer(ControlFrame(Proto.MSG_KEY, key))
                    sender.offer(pen)
                    sender.start()
                    try {
                        for (seq in 1..2) {
                            val (type, packet) = Proto.readFrame(input)
                            assertEquals(Proto.MSG_STREAM, type)
                            assertArrayEquals(Proto.penPacket(42, seq, listOf(pen)), packet)
                            if (seq == 1) {
                                val (kind, bytes) = Proto.readFrame(input)
                                assertEquals(Proto.MSG_KEY, kind)
                                assertArrayEquals(key, bytes)
                            }
                        }
                        assertFalse(sender.usingUdp)
                        assertEquals(1, fallbacks.get())
                    } finally {
                        sender.stop()
                    }
                }
            }
        }
    }

    @Test
    fun aStalledSenderDisconnectsInsteadOfQueuingForever() {
        Socket().use { socket ->
            val sender = InputSender(socket, null, 1) {}
            val event = PenSample(0, 10, 20, 0, 0, 0, 0)
            repeat(4096) { sender.offer(event) }
            assertFalse(socket.isClosed)
            sender.offer(event)
            assertTrue(socket.isClosed)
        }
    }
}
