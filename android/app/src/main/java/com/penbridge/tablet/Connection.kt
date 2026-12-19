package com.penbridge.tablet

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Connection to the PC server.
 *
 * Latency design:
 *  - every input event is handed to a dedicated high-priority sender thread
 *    through a blocking queue with non-blocking offers (the UI thread never touches the network);
 *  - pen samples go over UDP on Wi-Fi (no head-of-line blocking when a packet
 *    is lost: each packet carries the full pen state) with DSCP EF marking so
 *    Wi-Fi routers put them in the low-latency "voice" queue;
 *  - over USB (adb reverse) TCP with Nagle disabled is used;
 *  - while the pen is in range its state is repeated every 40 ms, so the PC
 *    can tell "pen held still" from "connection lost".
 */
class Connection(
    private val host: String,
    private val port: Int,
    private val serverName: String,
    private val prefs: Prefs,
    private val listener: Listener,
) {
    enum class State { CONNECTING, CONNECTED, NEED_PIN, DISCONNECTED, FAILED }

    /** All callbacks run on the main thread. */
    interface Listener {
        fun onState(state: State, message: String)
        fun onWelcome(w: Welcome)
        fun onInfo(level: String, text: String)
        fun onLatency(rttMs: Float)
    }

    class Welcome(
        val session: Int,
        val name: String,
        val os: String,
        val backend: String,
        val monitors: List<Monitor>,
        val capsPen: Boolean,
        val capsTouch: Boolean,
    )

    private class Frame(val type: Int, val payload: ByteArray)
    private class TouchList(val points: List<TouchPoint>)

    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<Any>()

    @Volatile private var running = false
    /** Incremented by every start()/stop(): threads of an older generation exit quietly. */
    @Volatile private var generation = 0
    @Volatile private var socket: Socket? = null
    @Volatile private var udp: DatagramSocket? = null
    @Volatile private var session = 0
    private var ioThread: Thread? = null

    @Volatile var connected = false
        private set
    @Volatile var usingUdp = false
        private set
    @Volatile private var udpSent = 0L

    val isUsb: Boolean get() = isLoopback(host)

    fun start(pin: String? = null) {
        stop()
        running = true
        val g = ++generation
        val t = Thread({ ioLoop(pin, g) }, "pb-io")
        ioThread = t
        t.start()
    }

    fun stop() {
        running = false
        generation++
        connected = false
        try { socket?.close() } catch (_: Exception) {}
        try { udp?.close() } catch (_: Exception) {}
        socket = null
        udp = null
        ioThread?.interrupt()
        ioThread = null
        queue.clear()
    }

    // ---- API used by the UI thread (non-blocking) ----

    fun sendPen(s: PenSample) {
        if (connected) queue.offer(s)
    }

    fun sendTouch(points: List<TouchPoint>) {
        if (connected) queue.offer(TouchList(points))
    }

    fun sendKey(keys: String, action: String) {
        val j = JSONObject().put("keys", keys).put("action", action)
        sendFrame(Proto.MSG_KEY, j.toString().toByteArray())
    }

    fun sendWheel(dx: Int, dy: Int, mods: Int) = sendFrame(Proto.MSG_WHEEL, Proto.wheel(dx, dy, mods))

    fun sendConfig(monitor: Int, area: FloatArray, mode: String, touch: String) {
        val a = org.json.JSONArray()
        area.forEach { a.put(it.toDouble()) }
        val j = JSONObject().put("monitor", monitor).put("area", a).put("mode", mode).put("touch", touch)
        sendFrame(Proto.MSG_CONFIG, j.toString().toByteArray())
    }

    private fun sendFrame(type: Int, payload: ByteArray) {
        if (connected) queue.offer(Frame(type, payload))
    }

    // ---- Internals ----

    /** Posts to the main thread, dropping the callback if this connection was restarted/stopped meanwhile. */
    private fun post(g: Int, f: () -> Unit) {
        main.post { if (generation == g) f() }
    }

    private fun deviceName(): String = android.os.Build.MODEL ?: "Android"

    private fun ioLoop(initialPin: String?, g: Int) {
        fun alive() = running && generation == g
        var pin = initialPin
        var backoff = 300L
        while (alive()) {
            post(g) { listener.onState(State.CONNECTING, "Connessione a ${serverName.ifEmpty { host }}…") }
            var reason: String? = null
            var sock: Socket? = null
            var u: DatagramSocket? = null
            var snd: Thread? = null
            try {
                sock = Socket()
                sock.tcpNoDelay = true
                try { sock.trafficClass = 0xB8 } catch (_: Exception) {}
                socket = sock
                sock.connect(InetSocketAddress(host, port), 3000)
                sock.soTimeout = 15000
                val out = sock.getOutputStream()
                val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))

                val peer = sock.inetAddress
                val ip = peer.hostAddress ?: throw IOException("Indirizzo del PC non disponibile")
                val token = if (pin.isNullOrEmpty() && !peer.isLoopbackAddress) prefs.tokenFor(ip, port) else null
                val hello = JSONObject()
                    .put("v", Proto.VERSION)
                    .put("device", deviceName())
                    .put("id", prefs.deviceId)
                    .put("app", BuildConfigCompat.VERSION)
                if (token != null) hello.put("token", token)
                if (!pin.isNullOrEmpty()) hello.put("pin", pin)
                out.write(Proto.frame(Proto.MSG_HELLO, hello.toString().toByteArray()))
                out.flush()
                pin = null // only sent once

                val (type, payload) = readFrame(inp)
                if (type == Proto.MSG_REJECT) {
                    val j = JSONObject(String(payload))
                    val r = j.optString("reason")
                    val msg = j.optString("message", "Connessione rifiutata")
                    post(g) { listener.onState(if (r == "pin") State.NEED_PIN else State.FAILED, msg) }
                    running = false
                    break
                }
                if (type != Proto.MSG_WELCOME) throw IOException("risposta inattesa")
                if (!alive()) break
                val reply = JSONObject(String(payload))
                val w = parseWelcome(reply)
                val newToken = reply.optString("token", "")
                if (!peer.isLoopbackAddress && newToken.isNotEmpty()) prefs.setToken(ip, port, newToken)

                val udpWanted = when (prefs.transport) {
                    "tcp" -> false
                    else -> !peer.isLoopbackAddress // adb reverse only forwards TCP
                }
                if (udpWanted) {
                    u = DatagramSocket()
                    try { u.trafficClass = 0xB8 } catch (_: Exception) {}
                    u.connect(peer, w.udpPort)
                    udp = u
                }
                session = w.session
                usingUdp = udpWanted
                udpSent = 0
                queue.clear()
                connected = true
                backoff = 300L
                post(g) {
                    listener.onWelcome(w.welcome)
                    listener.onState(State.CONNECTED, w.welcome.name)
                }
                snd = Thread({ senderLoop(out, u, w.session, g) }, "pb-send")
                snd.start()

                // Reader loop.
                while (alive()) {
                    val (t, p) = readFrame(inp)
                    when (t) {
                        Proto.MSG_PONG -> handlePong(p, g)
                        Proto.MSG_INFO -> {
                            val j = JSONObject(String(p))
                            post(g) { listener.onInfo(j.optString("level"), j.optString("text")) }
                        }
                        Proto.MSG_BYE -> {
                            val txt = try { JSONObject(String(p)).optString("text") } catch (_: Exception) { "" }
                            reason = txt.ifEmpty { "Il PC ha chiuso la connessione" }
                            running = false
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                if (alive()) reason = friendlyError(e)
            } finally {
                if (generation == g) connected = false
                try { sock?.close() } catch (_: Exception) {}
                try { u?.close() } catch (_: Exception) {}
                snd?.interrupt()
                try { snd?.join(200) } catch (_: InterruptedException) {}
            }
            val why = reason
            if (!alive()) {
                if (why != null) post(g) { listener.onState(State.FAILED, why) }
                break
            }
            post(g) { listener.onState(State.DISCONNECTED, (why ?: "Connessione persa") + " — riprovo…") }
            try {
                Thread.sleep(backoff)
            } catch (_: InterruptedException) {
                break
            }
            backoff = (backoff * 2).coerceAtMost(3000L)
        }
    }

    private class ParsedWelcome(val welcome: Welcome, val session: Int, val udpPort: Int)

    private fun parseWelcome(j: JSONObject): ParsedWelcome {
        val mons = ArrayList<Monitor>()
        val a = j.optJSONArray("monitors")
        if (a != null) for (i in 0 until a.length()) mons.add(Monitor.fromJson(a.getJSONObject(i)))
        if (mons.isEmpty()) mons.add(Monitor("Desktop", 0, 0, 1920, 1080, true))
        val caps = j.optJSONObject("caps") ?: JSONObject()
        val name = j.optString("name", host)
        val ma = org.json.JSONArray()
        mons.forEach { ma.put(it.toJson()) }
        prefs.lastMonitorsJson = ma.toString()
        val session = j.getLong("session").toInt()
        val w = Welcome(
            session, name, j.optString("os"), j.optString("backend"), mons,
            caps.optBoolean("pen", true), caps.optBoolean("touch", false),
        )
        return ParsedWelcome(w, session, j.optInt("udpPort", port))
    }

    private fun readFrame(inp: DataInputStream): Pair<Int, ByteArray> {
        val b = ByteArray(4)
        inp.readFully(b)
        val n = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
        if (n < 1 || n > (1 shl 20)) throw IOException("frame non valido")
        val type = inp.readUnsignedByte()
        val payload = ByteArray(n - 1)
        inp.readFully(payload)
        return type to payload
    }

    private fun handlePong(p: ByteArray, g: Int) {
        if (p.size < 8) return
        val bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        val sent = bb.long
        val rtt = (System.nanoTime() - sent) / 1e6f
        post(g) { listener.onLatency(rtt) }
        // The server appends how many UDP packets it accepted. If we sent
        // plenty and none arrived, a firewall is blocking UDP: switch to TCP.
        if (p.size >= 16 && usingUdp) {
            val serverUdp = bb.long
            if (serverUdp == 0L && udpSent >= 30) {
                usingUdp = false
                post(g) { listener.onInfo("warn", "UDP bloccato (firewall?): passo a TCP. Funziona lo stesso.") }
            }
        }
    }

    private fun senderLoop(out: OutputStream, udp: DatagramSocket?, session: Int, g: Int) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
        } catch (_: Exception) {
        }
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
                u.send(DatagramPacket(bytes, bytes.size))
                udpSent++
            } else {
                out.write(Proto.frame(Proto.MSG_STREAM, bytes))
            }
        }

        fun flushPen(now: Long) {
            if (batch.isEmpty()) return
            sendStream(Proto.penPacket(session, ++seq, batch))
            lastPen = batch[batch.size - 1]
            lastPenSent = now
            batch.clear()
        }

        try {
            while (generation == g && connected && !Thread.currentThread().isInterrupted) {
                var item: Any? = queue.poll(20, TimeUnit.MILLISECONDS)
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
                        is Frame -> {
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
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
            // Closing our socket makes the reader thread notice and reconnect.
            if (generation == g) try { socket?.close() } catch (_: Exception) {}
        }
    }

    private fun friendlyError(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "Il PC non risponde"
        is java.net.ConnectException ->
            if (isUsb) "Server non raggiungibile via USB: avvia PenBridge sul PC con il cavo collegato"
            else "Server non raggiungibile: è avviato sul PC? Firewall?"
        is java.net.NoRouteToHostException -> "PC non raggiungibile su questa rete"
        is java.io.EOFException -> "Connessione chiusa dal PC"
        else -> e.message ?: e.javaClass.simpleName
    }

    companion object {
        fun isLoopback(host: String) = host == "127.0.0.1" || host == "localhost" || host == "::1"
    }
}
