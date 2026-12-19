package com.penbridge.tablet.network

import com.penbridge.tablet.BuildConfig
import com.penbridge.tablet.Prefs
import com.penbridge.tablet.protocol.ControlFrame
import com.penbridge.tablet.protocol.TouchList
import com.penbridge.tablet.protocol.Monitor
import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import com.penbridge.tablet.protocol.TouchPoint
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Owns connection retries, handshake and server messages. InputSender owns all
 * post-handshake writes, buffering and state repetition for one session. */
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

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var worker: Worker? = null

    val usingUdp get() = worker?.sender?.usingUdp == true
    val isUsb get() = isLoopback(host)

    /** start/stop and input submissions run on the UI thread. */
    fun start(pin: String? = null) {
        stop()
        val next = Worker()
        worker = next
        next.start(pin)
    }

    fun stop() {
        val previous = worker
        worker = null
        previous?.stop()
    }

    // ---- API used by the UI thread (non-blocking) ----

    fun sendPen(s: PenSample) {
        worker?.sender?.offer(s)
    }

    fun sendTouch(points: List<TouchPoint>) {
        worker?.sender?.offer(TouchList(points))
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
        worker?.sender?.offer(ControlFrame(type, payload))
    }

    // A worker belongs to a single start() call. A late exception from an old
    // worker must never close or consume input from a replacement connection.
    private inner class Worker {
        @Volatile var sender: InputSender? = null
            private set
        @Volatile private var socket: Socket? = null
        private lateinit var thread: Thread
        private val active get() = worker === this

        fun start(pin: String?) {
            thread = Thread({ connectLoop(pin) }, "pb-io")
            thread.start()
        }

        fun stop() {
            thread.interrupt()
            runCatching { socket?.close() }
        }

        private fun post(action: () -> Unit) {
            main.post { if (active) action() }
        }

        private fun connectLoop(initialPin: String?) {
            var pin = initialPin
            var backoff = 300L
            while (active) {
                post { listener.onState(State.CONNECTING, "Connessione a ${serverName.ifEmpty { host }}…") }
                try {
                    Socket().use { tcp ->
                        socket = tcp
                        if (!active) return
                        tcp.tcpNoDelay = true
                        runCatching { tcp.trafficClass = 0xB8 }
                        tcp.connect(InetSocketAddress(host, port), 3000)
                        tcp.soTimeout = 15000
                        if (!active) return
                        val input = DataInputStream(BufferedInputStream(tcp.getInputStream()))
                        val peer = tcp.inetAddress
                        val ip = peer.hostAddress ?: throw IOException("Indirizzo del PC non disponibile")
                        val token = if (pin.isNullOrEmpty() && !peer.isLoopbackAddress) prefs.tokenFor(ip, port) else null
                        tcp.getOutputStream().write(hello(pin, token))
                        pin = null
                        val (type, payload) = Proto.readFrame(input)
                        if (!active) return
                        val reply = JSONObject(String(payload))
                        if (type == Proto.MSG_REJECT) {
                            val state = if (reply.optString("reason") == "pin") State.NEED_PIN else State.FAILED
                            post { listener.onState(state, reply.optString("message", "Connessione rifiutata")) }
                            return
                        }
                        if (type != Proto.MSG_WELCOME) throw IOException("Risposta inattesa")
                        val welcome = parseWelcome(reply)
                        val newToken = reply.optString("token", "")
                        if (!peer.isLoopbackAddress && newToken.isNotEmpty()) prefs.setToken(ip, port, newToken)

                        val udp = openUdp(peer, reply.optInt("udpPort", port))
                        val output = InputSender(tcp, udp, welcome.session, ::fallback)
                        sender = output
                        backoff = 300L
                        post {
                            if (sender === output) {
                                listener.onWelcome(welcome)
                                listener.onState(State.CONNECTED, welcome.name)
                            }
                        }
                        output.start()
                        readMessages(input, output)
                        return // explicit Bye, do not reconnect
                    }
                } catch (e: Exception) {
                    if (!active) return
                    val reason = friendlyError(e)
                    post { listener.onState(State.DISCONNECTED, "$reason — riprovo…") }
                } finally {
                    sender?.stop()
                    sender = null
                    socket = null
                }
                try {
                    Thread.sleep(backoff)
                } catch (_: InterruptedException) {
                    return
                }
                backoff = (backoff * 2).coerceAtMost(3000L)
            }
        }

        private fun fallback() {
            post { listener.onInfo("warn", "UDP non disponibile, passo a TCP.") }
        }

        private fun openUdp(peer: InetAddress, udpPort: Int): DatagramSocket? {
            if (peer.isLoopbackAddress || prefs.transport == "tcp" || udpPort == 0) return null
            var socket: DatagramSocket? = null
            return try {
                val datagram = DatagramSocket()
                socket = datagram
                runCatching { datagram.trafficClass = 0xB8 }
                datagram.connect(peer, udpPort)
                datagram
            } catch (_: Exception) {
                socket?.close()
                fallback()
                null
            }
        }

        private fun readMessages(input: DataInputStream, output: InputSender) {
            while (active) {
                val (type, payload) = Proto.readFrame(input)
                when (type) {
                    Proto.MSG_PONG -> if (payload.size >= 8) {
                        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                        val rtt = (System.nanoTime() - bb.long) / 1e6f
                        post { listener.onLatency(rtt) }
                        if (bb.remaining() >= 8) output.acknowledgeUdp(bb.long)
                    }
                    Proto.MSG_INFO -> {
                        val info = JSONObject(String(payload))
                        post { listener.onInfo(info.optString("level"), info.optString("text")) }
                    }
                    Proto.MSG_BYE -> {
                        val text = runCatching { JSONObject(String(payload)).optString("text") }.getOrNull()
                        post { listener.onState(State.FAILED, text.orEmpty().ifEmpty { "Il PC ha chiuso la connessione" }) }
                        return
                    }
                }
            }
        }
    }

    private fun hello(pin: String?, token: String?): ByteArray {
        val message = JSONObject()
            .put("v", Proto.VERSION)
            .put("device", android.os.Build.MODEL ?: "Android")
            .put("id", prefs.deviceId)
            .put("app", BuildConfig.VERSION_NAME)
        if (token != null) message.put("token", token)
        if (!pin.isNullOrEmpty()) message.put("pin", pin)
        return Proto.frame(Proto.MSG_HELLO, message.toString().toByteArray())
    }

    private fun parseWelcome(j: JSONObject): Welcome {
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
        return Welcome(
            session, name, j.optString("os"), j.optString("backend"), mons,
            caps.optBoolean("pen", true), caps.optBoolean("touch", false),
        )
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
