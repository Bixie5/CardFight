package com.dcimdrop

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Whoever is on screen listens; callbacks always arrive on the main thread. */
interface LinkListener {
    fun onLink(host: Boolean)
    fun onMessage(m: IntArray)
}

/**
 * One connection between the two phones for the whole app run (menu and every game).
 * Same hotspot: the phone hosting it listens, the joined phone connects to its gateway.
 * With a relay configured, both phones meet at the relay instead (see RelayConfig, Role).
 * Messages are small int arrays. Messages that arrive while no screen is listening
 * (for example while switching from the menu to a game) are held and handed over
 * as soon as the next screen attaches.
 */
object Link {

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var active = false
    @Volatile private var gen = 0
    @Volatile var connected = false
        private set
    @Volatile var isHost = false
        private set
    /** The other phone's address, when reachable directly (hotspot or same Wi-Fi); null over the relay. */
    @Volatile var peerAddress: InetAddress? = null
        private set
    private const val LAN_DISCOVERY_MS = 3000L
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var current: Socket? = null
    private var server: ServerSocket? = null
    private var sender: ExecutorService = Executors.newSingleThreadExecutor()
    private var appCtx: Context? = null

    private var listener: LinkListener? = null          // main thread only
    private val queue = ArrayList<IntArray>()            // main thread only

    @Synchronized
    fun start(ctx: Context) {
        if (active) return
        appCtx = ctx.applicationContext
        active = true
        gen++
        sender = Executors.newSingleThreadExecutor()
        val mine = gen
        Thread { loop(mine) }.apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        active = false
        connected = false
        try { current?.close() } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        server = null
        sender.shutdown()
    }

    /** Drops the current connection so the loop reconnects (used after the role changes). */
    fun reconnect() {
        try { current?.close() } catch (_: Exception) {}
    }

    fun send(vararg v: Int) {
        val msg = v.copyOf()
        try {
            sender.execute {
                try {
                    val o = out ?: return@execute
                    o.writeByte(msg.size)
                    for (x in msg) o.writeInt(x)
                    o.flush()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    // ---- main-thread listener handling ----

    fun attach(l: LinkListener) {
        listener = l
        if (connected) l.onLink(isHost)
        if (queue.isNotEmpty()) {
            val pending = ArrayList(queue)
            queue.clear()
            for (m in pending) deliver(m)
        }
    }

    fun detach(l: LinkListener) {
        if (listener === l) listener = null
    }

    private fun deliver(m: IntArray) {
        val l = listener
        if (l == null) queue.add(m) else l.onMessage(m)
    }

    // ---- network thread ----

    private fun loop(myGen: Int) {
        while (active && gen == myGen) {
            var socket: Socket? = null
            var host = false
            try {
                val gw = findWifiGateway()
                if (!RelayConfig.enabled) {
                    // Hotspot only, exactly as before: the host listens, the joined phone
                    // connects to its gateway. Nothing else to fall back to.
                    if (gw != null) {
                        socket = gw.first.socketFactory.createSocket()
                        socket.connect(InetSocketAddress(gw.second, GAME_PORT), 3000)
                    } else {
                        host = true
                        socket = listen()
                    }
                } else {
                    // Same hotspot first, exactly as above and with no extra delay. Failing
                    // that (a plain Wi-Fi router rather than a hotspot, or no Wi-Fi at all),
                    // try the same Wi-Fi network with a short broadcast search. Failing
                    // that (a genuinely different network), meet at the relay instead.
                    if (gw != null) {
                        socket = connectOrNull(
                            gw.first.socketFactory.createSocket(), InetSocketAddress(gw.second, GAME_PORT), 3000
                        )
                    }
                    if (socket == null) {
                        val receiver = Role.isReceiver(appCtx!!)
                        host = receiver
                        socket = if (receiver) {
                            LocalPeer.answerOnce(1500)
                            listen()
                        } else {
                            val peer = LocalPeer.findHost(appCtx!!, LAN_DISCOVERY_MS)
                            if (peer != null)
                                connectOrNull(Socket(), InetSocketAddress(peer, GAME_PORT), 3000)
                            else null
                        }
                    }
                    if (socket == null) {
                        val receiver = Role.isReceiver(appCtx!!)
                        host = receiver
                        val rs = RelaySocket(RelayConfig.ROOM, "game", if (receiver) "a" else "b")
                        socket = rs
                        current = rs                   // so stop() / reconnect() can cut the wait short
                        rs.open(60_000, 5 * 60_000)
                    }
                }
                if (socket != null) session(socket, host, myGen)
            } catch (_: Exception) {
                pause()
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                out = null
                current = null
                connected = false
                peerAddress = null
            }
        }
    }

    private fun connectOrNull(s: Socket, addr: InetSocketAddress, timeoutMs: Int): Socket? =
        try {
            s.connect(addr, timeoutMs)
            s
        } catch (_: Exception) {
            try { s.close() } catch (_: Exception) {}
            null
        }

    private fun listen(): Socket? {
        val srv = server ?: ServerSocket().also {
            it.reuseAddress = true
            it.bind(InetSocketAddress(GAME_PORT))
            it.soTimeout = 1000
            server = it
        }
        return try { srv.accept() } catch (_: SocketTimeoutException) { null }
    }

    private fun session(socket: Socket, host: Boolean, myGen: Int) {
        current = socket
        peerAddress = try { socket.inetAddress } catch (_: Exception) { null }
        socket.tcpNoDelay = true
        socket.keepAlive = true
        val din = DataInputStream(BufferedInputStream(socket.getInputStream()))
        out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        isHost = host
        connected = true
        main.post {
            queue.clear()
            listener?.onLink(host)
        }
        while (active && gen == myGen) {
            val n = din.readUnsignedByte()
            val m = IntArray(n) { din.readInt() }
            if (n == 0) continue
            if (m[0] == T_ARM) {
                TransferArm.arm()
            } else {
                main.post { deliver(m) }
            }
        }
    }

    private fun pause() {
        try { Thread.sleep(1000) } catch (_: InterruptedException) {}
    }

    @Suppress("DEPRECATION")
    private fun findWifiGateway(): Pair<Network, InetAddress>? {
        val cm = appCtx?.getSystemService(ConnectivityManager::class.java) ?: return null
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
