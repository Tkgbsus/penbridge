package com.penbridge.tablet.network

import com.penbridge.tablet.protocol.Proto
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** Finds PenBridge servers on the local networks (Wi-Fi, USB tethering…) by UDP broadcast. */
object Discovery {
    data class Server(val name: String, val host: String, val port: Int, val os: String, val pin: Boolean)

    /** Scans for [timeoutMs]; [onFound] and [onDone] are called on the main thread. */
    fun scan(timeoutMs: Long = 1500, onFound: (Server) -> Unit, onDone: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread({
            val seen = HashSet<String>()
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket()
                sock.broadcast = true
                sock.soTimeout = 200
                val query = Proto.DISCOVERY_QUERY.toByteArray()
                val targets = broadcastAddresses()
                val start = System.currentTimeMillis()
                var nextSend = 0L
                val buf = ByteArray(1024)
                while (System.currentTimeMillis() - start < timeoutMs) {
                    val elapsed = System.currentTimeMillis() - start
                    if (elapsed >= nextSend) {
                        for (t in targets) {
                            try {
                                sock.send(DatagramPacket(query, query.size, t, Proto.DISCOVERY_PORT))
                            } catch (_: Exception) {
                            }
                        }
                        nextSend = elapsed + 400
                    }
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val s = String(pkt.data, 0, pkt.length)
                        if (!s.startsWith(Proto.DISCOVERY_REPLY)) continue
                        val j = JSONObject(s.substring(Proto.DISCOVERY_REPLY.length))
                        val host = pkt.address.hostAddress ?: continue
                        if (!seen.add(host)) continue
                        val srv = Server(
                            j.optString("name", host), host, j.optInt("port", Proto.PORT),
                            j.optString("os"), j.optBoolean("pin"),
                        )
                        main.post { onFound(srv) }
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            } finally {
                sock?.close()
                main.post(onDone)
            }
        }, "pb-discovery").start()
    }

    private fun broadcastAddresses(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        try {
            out.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    ia.broadcast?.let { out.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        return out.toList()
    }
}
