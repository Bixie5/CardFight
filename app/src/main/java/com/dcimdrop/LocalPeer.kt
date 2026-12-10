package com.dcimdrop

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Finds the other phone on the same Wi-Fi network when neither phone is hosting a hotspot
 * (the hotspot case doesn't need this: Link already finds the hosting phone directly, as
 * the network's default gateway). Used only when a relay is configured (see RelayConfig),
 * since the same room code it carries is also what keeps this from pairing with a stranger's
 * phone on a shared Wi-Fi network.
 *
 * A short burst of UDP broadcasts, answered by whichever phone is listening (the host; see
 * Role). Some Wi-Fi networks (many public or campus ones) block broadcast between clients,
 * in which case this finds nothing and the caller falls back to the relay.
 */
/**
 * The two small messages the discovery search sends: a probe the guest broadcasts, and the
 * reply the host sends back. Both carry the shared room code, so this only pairs with the
 * same two phones that are also using the relay (see RelayConfig) — never a stranger's phone
 * on the same Wi-Fi. Kept separate from LocalPeer because it has no Android dependency, so
 * it's easy to test on its own.
 */
object DiscoveryProtocol {
    fun probe(room: String): ByteArray = ("CFHELLO:" + room).toByteArray(Charsets.UTF_8)
    fun reply(room: String): ByteArray = ("CFHERE:" + room).toByteArray(Charsets.UTF_8)

    fun isProbe(buf: ByteArray, len: Int, room: String): Boolean = matches(buf, len, probe(room))
    fun isReply(buf: ByteArray, len: Int, room: String): Boolean = matches(buf, len, reply(room))

    private fun matches(buf: ByteArray, len: Int, want: ByteArray): Boolean =
        len == want.size && (0 until len).all { buf[it] == want[it] }
}

object LocalPeer {
    private const val DISCOVERY_PORT = 8771

    /** Pure, so it's easy to test: the broadcast address of an IPv4 network, e.g. 192.168.1.37/24 -> 192.168.1.255. */
    fun broadcastAddress(ip: ByteArray, prefixLength: Int): ByteArray {
        require(ip.size == 4) { "need an IPv4 address" }
        val maskBits = prefixLength.coerceIn(0, 32)
        var hostBits = 32 - maskBits
        val out = ip.copyOf()
        for (i in 3 downTo 0) {
            if (hostBits <= 0) break
            val bits = minOf(8, hostBits)
            val mask = ((1 shl bits) - 1) and 0xFF
            out[i] = (out[i].toInt() or mask).toByte()
            hostBits -= bits
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun wifiBroadcastTargets(ctx: Context): List<InetAddress> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val out = ArrayList<InetAddress>()
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val props = cm.getLinkProperties(n) ?: continue
            for (la in props.linkAddresses) {
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    try {
                        out.add(InetAddress.getByAddress(broadcastAddress(addr.address, la.prefixLength)))
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return out.distinct()
    }

    /**
     * Guest side: broadcasts on every Wi-Fi network this phone has until the host answers,
     * or [timeoutMs] runs out. Returns the host's address, or null if nothing answered.
     */
    fun findHost(ctx: Context, timeoutMs: Long): InetAddress? {
        val targets = wifiBroadcastTargets(ctx)
        if (targets.isEmpty()) return null
        return try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 300
                val probe = DiscoveryProtocol.probe(RelayConfig.ROOM)
                val buf = ByteArray(64)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    for (t in targets) {
                        try {
                            sock.send(DatagramPacket(probe, probe.size, t, DISCOVERY_PORT))
                        } catch (_: Exception) {
                        }
                    }
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        if (DiscoveryProtocol.isReply(buf, packet.length, RelayConfig.ROOM)) {
                            return@use packet.address
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Host side: answers any matching probe for up to [timeoutMs] (one short burst per call). */
    fun answerOnce(timeoutMs: Long) {
        try {
            DatagramSocket(DISCOVERY_PORT).use { sock ->
                sock.soTimeout = timeoutMs.toInt().coerceAtLeast(1)
                val reply = DiscoveryProtocol.reply(RelayConfig.ROOM)
                val buf = ByteArray(64)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        if (DiscoveryProtocol.isProbe(buf, packet.length, RelayConfig.ROOM)) {
                            sock.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                        }
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}
