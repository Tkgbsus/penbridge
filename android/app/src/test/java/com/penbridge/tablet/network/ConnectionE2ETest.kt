package com.penbridge.tablet.network

import com.penbridge.tablet.Prefs
import com.penbridge.tablet.protocol.PenSample
import com.penbridge.tablet.protocol.Proto
import android.os.Looper
import org.robolectric.RuntimeEnvironment
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * End-to-end: the app's real Connection/Proto code against the real Go server
 * binary in --dry-run mode. Runs only when PENBRIDGE_SERVER_BIN points to the
 * server executable (see README, "Compilare da sorgente").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ConnectionE2ETest {
    @get:Rule val home = TemporaryFolder()
    private val connections = mutableListOf<Connection>()
    private var proc: Process? = null
    private val out = CopyOnWriteArrayList<String>()
    private val states = CopyOnWriteArrayList<String>()
    private var welcome: Connection.Welcome? = null

    @After
    fun tearDown() {
        connections.forEach { it.stop() }
        proc?.let {
            it.destroy()
            if (!it.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) it.destroyForcibly()
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun lanIp(): String? = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is Inet4Address }?.hostAddress

    private fun startServer(port: Int, localOnly: Boolean = false) {
        val bin = System.getenv("PENBRIDGE_SERVER_BIN")
        assumeTrue("PENBRIDGE_SERVER_BIN not set", bin != null)
        assertTrue("Server is not executable: $bin", File(requireNotNull(bin)).canExecute())
        val pb = ProcessBuilder(bin, "-dry-run", "-v", "-adb", "off", "-port", port.toString(), "-name", "E2E")
        if (localOnly) pb.command().add("-local-only")
        pb.environment()["XDG_CONFIG_HOME"] = home.root.absolutePath
        pb.environment()["HOME"] = home.root.absolutePath
        pb.redirectErrorStream(true)
        val p = pb.start()
        proc = p
        Thread {
            p.inputStream.bufferedReader().forEachLine { out.add(it) }
        }.apply { isDaemon = true }.start()
        waitFor("server banner") { out.any { it.contains("In attesa del tablet") } }
    }

    private fun waitFor(what: String, timeoutMs: Long = 5000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            if (cond()) return
            Thread.sleep(10)
        }
        throw AssertionError("timeout waiting for $what\nserver output:\n${out.joinToString("\n")}\nstates: $states")
    }

    private fun listener() = object : Connection.Listener {
        override fun onState(state: Connection.State, message: String) { states.add("$state:$message") }
        override fun onWelcome(w: Connection.Welcome) { welcome = w }
        override fun onInfo(level: String, text: String) { states.add("INFO:$text") }
        override fun onLatency(rttMs: Float) {}
    }

    private fun pen(flags: Int, x: Int, y: Int, p: Int) = PenSample(flags, x, y, p, 0, 0, 0)

    private fun drawStroke(c: Connection) {
        val r = Proto.PEN_IN_RANGE
        val k = Proto.PEN_IN_RANGE or Proto.PEN_CONTACT
        c.sendPen(pen(r, 0, 0, 0))
        c.sendPen(pen(k, 32768, 32768, 40000))
        c.sendPen(pen(k, 65535, 65535, 65535))
        c.sendPen(pen(r, 65535, 65535, 0))
        c.sendPen(pen(0, 65535, 65535, 0))
    }

    private fun connect(ip: String, port: Int, prefs: Prefs) =
        Connection(ip, port, "E2E", prefs, listener()).also {
            connections.add(it)
            it.start()
        }

    @Test
    fun pairAndReconnectOverLan() {
        val ip = lanIp()
        assumeTrue("no LAN address", ip != null)
        val port = freePort()
        startServer(port)
        val pin = out.first { it.contains("PIN") }.substringAfter(":").trim().take(4)
        val prefs = Prefs(RuntimeEnvironment.getApplication())

        // 1) First contact over the LAN: the PC asks for the PIN.
        val c = connect(ip!!, port, prefs)
        waitFor("PIN request") { states.any { it.startsWith("NEED_PIN") } }

        // 2) With the PIN: connected, monitors received, token stored.
        c.start(pin)
        waitFor("connected") { states.any { it.startsWith("CONNECTED") } }
        assertEquals(2, welcome!!.monitors.size)
        assertEquals("dry-run", welcome!!.backend)
        assertTrue(prefs.tokenFor(ip, port) != null)
        assertTrue("LAN should use UDP", c.usingUdp)

        // 3) Map to monitor 2 (1920,0 2560x1440) and draw a stroke over UDP.
        c.sendConfig(1, floatArrayOf(0f, 0f, 1f, 1f), "pen", "off")
        waitFor("monitor config applied before UDP") { out.any { it.contains("config: monitor=1") } }
        drawStroke(c)
        c.sendKey("ctrl+z", "tap")
        waitFor("pen down on monitor 2") { out.any { it.contains("contact=true") && it.contains("at (3200,720)") } }
        waitFor("pen left range") { out.count { it.contains("inRange=false") } >= 1 }
        waitFor("undo key") { out.any { it.contains("key [ctrl z] down=true") } }
        c.stop()

        // 4) Reconnect: the stored token is enough, no PIN.
        states.clear()
        val reconnected = connect(ip, port, prefs)
        waitFor("reconnected with token") { states.any { it.startsWith("CONNECTED") } }
        assertTrue(states.none { it.startsWith("NEED_PIN") })
        reconnected.stop()

        // A second endpoint announcing the same name must not receive the token.
        ServerSocket(0).use { other ->
            other.soTimeout = 3000
            val second = Connection(ip, other.localPort, "E2E", prefs, listener())
            second.start()
            try {
                other.accept().use { socket ->
                    socket.soTimeout = 3000
                    val input = java.io.DataInputStream(socket.getInputStream())
                    val (kind, payload) = Proto.readFrame(input)
                    assertEquals(Proto.MSG_HELLO, kind)
                    assertTrue(!org.json.JSONObject(String(payload)).has("token"))
                }
            } finally {
                second.stop()
            }
        }
    }

    // Runs even on machines without a LAN interface.
    @Test
    fun drawAndRestartWithLocalOnlyServer() {
        val port = freePort()
        startServer(port, localOnly = true)
        val prefs = Prefs(RuntimeEnvironment.getApplication())
        val c = connect("127.0.0.1", port, prefs)
        waitFor("connected over loopback") { states.any { it.startsWith("CONNECTED") } }
        assertTrue("USB must use TCP", !c.usingUdp)
        c.sendConfig(0, floatArrayOf(0f, 0f, 1f, 1f), "pen", "off")
        drawStroke(c)
        waitFor("pen down on monitor 1 via TCP") { out.any { it.contains("contact=true") && it.contains("at (960,540)") } }
        waitFor("pen left range via TCP") { out.any { it.contains("inRange=false") } }
        states.clear()
        c.start()
        waitFor("same client restarted") { states.any { it.startsWith("CONNECTED") } }
        c.sendKey("space", "down")
        waitFor("new sender active") { out.any { it.contains("key [space] down=true") } }
        c.stop()
        waitFor("key released on stop") { out.any { it.contains("key [space] down=false") } }
    }
}
