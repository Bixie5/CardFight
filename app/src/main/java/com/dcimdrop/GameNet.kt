package com.dcimdrop

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

const val GAME_PORT = 8766

/**
 * Links the two phones for the game. The phone that is the hotspot host listens;
 * the phone joined to the hotspot connects to its gateway. Tiny messages only.
 */
class GameNet(
    private val ctx: Context,
    private val onConnected: (isHost: Boolean) -> Unit,
    private val onChoice: (turn: Int, choice: Choice) -> Unit
) {
    @Volatile private var active = true
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var current: Socket? = null
    private var server: ServerSocket? = null
    private val sender = Executors.newSingleThreadExecutor()

    fun start() {
        Thread { loop() }.apply { isDaemon = true }.start()
    }

    fun send(turn: Int, c: Choice) {
        sender.execute {
            try {
                out?.let {
                    it.writeInt(turn)
                    it.writeByte(c.card.ordinal)
                    it.writeByte(c.level)
                    it.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun close() {
        active = false
        try { current?.close() } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        sender.shutdown()
    }

    private fun loop() {
        while (active) {
            var socket: Socket? = null
            var host = false
            try {
                val gw = findWifiGateway()
                if (gw != null) {
                    socket = gw.first.socketFactory.createSocket()
                    socket.connect(InetSocketAddress(gw.second, GAME_PORT), 3000)
                } else {
                    host = true
                    val srv = server ?: ServerSocket().also {
                        it.reuseAddress = true
                        it.bind(InetSocketAddress(GAME_PORT))
                        it.soTimeout = 1000
                        server = it
                    }
                    socket = try { srv.accept() } catch (_: SocketTimeoutException) { null }
                }
                if (socket != null) session(socket, host)
            } catch (_: Exception) {
                pause()
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                out = null
                current = null
            }
        }
    }

    private fun session(socket: Socket, host: Boolean) {
        current = socket
        socket.tcpNoDelay = true
        socket.keepAlive = true
        val din = DataInputStream(BufferedInputStream(socket.getInputStream()))
        out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        onConnected(host)
        while (active) {
            val turn = din.readInt()
            val card = din.readByte().toInt()
            val level = din.readByte().toInt()
            if (card !in 0..2 || level !in 1..3) continue
            onChoice(turn, Choice(Card.values()[card], level))
        }
    }

    private fun pause() {
        try { Thread.sleep(1000) } catch (_: InterruptedException) {}
    }

    @Suppress("DEPRECATION")
    private fun findWifiGateway(): Pair<Network, InetAddress>? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val gw = cm.getLinkProperties(n)?.routes
                ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway ?: continue
            return n to gw
        }
        return null
    }
}
