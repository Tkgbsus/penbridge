package com.penbridge.tablet.network

import android.os.Process
import android.os.SystemClock
import com.penbridge.tablet.protocol.ControlFrame
import com.penbridge.tablet.protocol.Outgoing
import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import com.penbridge.tablet.protocol.TouchList
import com.penbridge.tablet.protocol.TouchPoint
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One sender per accepted handshake. Only this thread writes to the stream
 * after Hello. Reconnection gets a fresh queue, sequence and heartbeat state.
 */
internal class InputSender(
    private val tcp: Socket,
    private val udp: DatagramSocket?,
    private val session: Int,
    private val onFallback: () -> Unit,
) {
    private val queue = LinkedBlockingQueue<Outgoing>(4096)
    private val udpEnabled = AtomicBoolean(udp != null)
    private val thread = Thread(::run, "pb-send")
    @Volatile private var udpSent = 0L
    private val progress = UdpProgress()

    val usingUdp get() = udpEnabled.get()

    fun start() = thread.start()

    fun stop() {
        thread.interrupt()
        udp?.close()
    }

    fun offer(event: Outgoing) {
        // A dropped release can leave a key held. A stalled transport is safer
        // to disconnect so the server releases inputs and the client retries.
        if (!queue.offer(event)) runCatching { tcp.close() }
    }

    fun acknowledgeUdp(received: Long) {
        if (usingUdp && progress.isStalled(udpSent, received)) disableUdp()
    }

    private fun disableUdp() {
        if (udpEnabled.getAndSet(false)) onFallback()
    }

    private fun run() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        try {
            sendLoop()
        } catch (_: InterruptedException) {
            // The reader is shutting down this session.
        } catch (_: IOException) {
            runCatching { tcp.close() }
        }
    }

    private fun sendLoop() {
        val out = tcp.getOutputStream()
        val batch = ArrayList<PenSample>(Proto.MAX_PEN_SAMPLES)
        var lastPen: PenSample? = null
        var lastPenSent = 0L
        var lastTouch: List<TouchPoint> = emptyList()
        var lastTouchSent = 0L
        var lastPing = 0L
        var seq = 0

        fun sendStream(bytes: ByteArray) {
            val u = udp
            if (usingUdp && u != null) {
                try {
                    u.send(DatagramPacket(bytes, bytes.size))
                    udpSent++
                    return
                } catch (_: IOException) {
                    if (thread.isInterrupted) throw InterruptedException()
                    disableUdp()
                }
            }
            out.write(Proto.frame(Proto.MSG_STREAM, bytes))
        }

        fun flushPen(now: Long) {
            if (batch.isEmpty()) return
            sendStream(Proto.penPacket(session, ++seq, batch))
            lastPen = batch[batch.size - 1]
            lastPenSent = now
            batch.clear()
        }

        while (!thread.isInterrupted && !tcp.isClosed) {
            var item: Outgoing? = queue.poll(20, TimeUnit.MILLISECONDS)
            val now = SystemClock.uptimeMillis()
            var drained = 0
            while (item != null) {
                when (item) {
                    is PenSample -> {
                        batch.add(item)
                        if (batch.size >= Proto.MAX_PEN_SAMPLES) flushPen(now)
                    }
                    is TouchList -> {
                        flushPen(now)
                        sendStream(Proto.touchPacket(session, ++seq, item.points))
                        lastTouch = item.points
                        lastTouchSent = now
                    }
                    is ControlFrame -> {
                        flushPen(now)
                        out.write(Proto.frame(item.type, item.payload))
                    }
                }
                if (++drained >= 256) break
                item = queue.poll()
            }
            flushPen(now)
            val lp = lastPen
            if (lp != null && lp.inRange && now - lastPenSent >= 40) {
                batch.add(lp)
                flushPen(now)
            }
            if (lastTouch.isNotEmpty() && now - lastTouchSent >= 100) {
                sendStream(Proto.touchPacket(session, ++seq, lastTouch))
                lastTouchSent = now
            }
            if (now - lastPing >= 1000) {
                val p = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(System.nanoTime()).array()
                out.write(Proto.frame(Proto.MSG_PING, p))
                lastPing = now
            }
        }
    }
}

/** Updated by the TCP reader on each Pong. Only measure traffic since the last
 * increase, so occasional loss cannot permanently exhaust the threshold. */
internal class UdpProgress {
    private var lastReceived = 0L
    private var sentAtProgress = 0L

    fun isStalled(sent: Long, received: Long): Boolean {
        if (received > lastReceived) {
            lastReceived = received
            sentAtProgress = sent
        }
        return sent - sentAtProgress >= 30
    }
}
