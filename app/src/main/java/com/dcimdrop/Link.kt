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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Whoever is on screen listens; callbacks always arrive on the main thread. */
interface LinkListener {
    fun onLink(host: Boolean)

    /** [from] = player number of the sender when we are the host (1..3), otherwise 0. */
    fun onMessage(m: IntArray, from: Int)

    /** The number of phones playing changed (or our own player number was assigned). */
    fun onRoster() {}
}

/**
 * The connection between the phones for the whole app run (menu and every game).
 *
 * Hotspot: the phone hosting the hotspot listens and accepts up to 3 guests; every guest
 * connects to its gateway. The host is player 0, guests are players 1..3 in the order they
 * joined. [send] on the host goes to every guest, on a guest it goes to the host only.
 * With a relay configured, two phones meet at the relay instead (see RelayConfig, Role, LocalPeer).
 *
 * Messages are small int arrays. Messages that arrive while no screen is listening
 * (for example while switching from the menu to a game) are held and handed over
 * as soon as the next screen attaches.
 */
object Link {

    private val main = Handler(Looper.getMainLooper())

    private class Peer(val socket: Socket) {
        val din = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        @Volatile var idx = 0
    }

    @Volatile private var active = false
    @Volatile private var gen = 0
    @Volatile var connected = false
        private set
    @Volatile var isHost = false
        private set
    /** This phone's player number: 0 for the host, 1..3 for guests. */
    @Volatile var myIndex = 0
        private set
    /** How many phones are playing, including this one. */
    @Volatile var playerCount = 1
        private set

    /** The host's address, when this phone is a guest and reaches it directly (hotspot or same Wi-Fi); null over the relay. */
    @Volatile var peerAddress: InetAddress? = null
        private set
    private const val LAN_DISCOVERY_MS = 3000L

    private val peers = CopyOnWriteArrayList<Peer>()
    @Volatile private var current: Socket? = null
    private var server: ServerSocket? = null
    private var sender: ExecutorService = Executors.newSingleThreadExecutor()
    private var appCtx: Context? = null

    private var listener: LinkListener? = null                 // main thread only
    private val queue = ArrayList<Pair<IntArray, Int>>()        // main thread only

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
        closePeers()
        try { current?.close() } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        server = null
        sender.shutdown()
        peers.clear()
        playerCount = 1
        myIndex = 0
    }

    /** Drops the current connections so the loop reconnects (used after the role changes). */
    fun reconnect() {
        closePeers()
        try { current?.close() } catch (_: Exception) {}
    }

    private fun closePeers() {
        for (p in peers) try { p.socket.close() } catch (_: Exception) {}
    }

    /** Host: to every guest. Guest: to the host. */
    fun send(vararg v: Int) {
        val msg = v.copyOf()
        try {
            sender.execute { for (p in peers) write(p, msg) }
        } catch (_: Exception) {
        }
    }

    private fun write(p: Peer, msg: IntArray) {
        try {
            synchronized(p.out) {
                p.out.writeByte(msg.size)
                for (x in msg) p.out.writeInt(x)
                p.out.flush()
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
            for ((m, from) in pending) deliver(m, from)
        }
    }

    fun detach(l: LinkListener) {
        if (listener === l) listener = null
    }

    private fun deliver(m: IntArray, from: Int) {
        val l = listener
        if (l == null) queue.add(m to from) else l.onMessage(m, from)
    }

    // ---- network threads ----

    private fun loop(myGen: Int) {
        while (active && gen == myGen) {
            var socket: Socket? = null
            try {
                if (RelayConfig.enabled) {
                    // Same hotspot first, with no extra delay. Failing that, the same Wi-Fi
                    // network with a short broadcast search. Failing that, meet at the relay.
                    // (Relay and same-Wi-Fi play are two phones only.)
                    val gw = findWifiGateway()
                    var host = false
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
                    blockingSession(socket!!, host, myGen)
                } else {
                    // Same hotspot: the host listens, joined phones connect to its gateway.
                    val hosting = isHost && peers.isNotEmpty()
                    val gw = if (hosting) null else findWifiGateway()
                    if (gw != null) {
                        socket = gw.first.socketFactory.createSocket()
                        socket.connect(InetSocketAddress(gw.second, GAME_PORT), 3000)
                        blockingSession(socket, false, myGen)
                    } else {
                        val s = listen()
                        if (s != null) {
                            if (peers.size >= MAX_PHONES - 1) {
                                try { s.close() } catch (_: Exception) {}
                            } else {
                                addHostPeer(s, myGen)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                pause()
            } finally {
                if (socket != null) {
                    try { socket.close() } catch (_: Exception) {}
                    current = null
                }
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

    /** Host side of the hotspot: every guest gets its own reader thread. */
    private fun addHostPeer(s: Socket, myGen: Int) {
        s.tcpNoDelay = true
        s.keepAlive = true
        val p = Peer(s)
        isHost = true
        peers.add(p)
        rosterChanged(true)
        Thread {
            try { readLoop(p, myGen) } catch (_: Exception) {}
            peers.remove(p)
            try { s.close() } catch (_: Exception) {}
            if (active && gen == myGen) rosterChanged(false)
        }.apply { isDaemon = true }.start()
    }

    /** Guest side (or the relay host): one peer, handled on the loop thread until it drops. */
    private fun blockingSession(socket: Socket, host: Boolean, myGen: Int) {
        current = socket
        socket.tcpNoDelay = true
        socket.keepAlive = true
        val p = Peer(socket)
        isHost = host
        peerAddress = if (host) null else try { socket.inetAddress } catch (_: Exception) { null }
        peers.clear()
        peers.add(p)
        if (host) {
            rosterChanged(true)
        } else {
            myIndex = 1
            playerCount = 2
            connected = true
            main.post {
                queue.clear()
                listener?.onLink(false)
            }
        }
        try {
            readLoop(p, myGen)
        } catch (_: Exception) {
        } finally {
            peers.remove(p)
            connected = false
            peerAddress = null
            if (host) rosterChanged(false)
        }
        pause()
    }

    /** Host only: renumber the guests 1..n in join order, tell each one, tell the screen. */
    private fun rosterChanged(joined: Boolean) {
        synchronized(peers) {
            for ((i, p) in peers.withIndex()) p.idx = i + 1
            myIndex = 0
            playerCount = peers.size + 1
            connected = peers.isNotEmpty()
            val count = playerCount
            for (p in peers) {
                val msg = intArrayOf(T_HELLO, p.idx, count)
                try { sender.execute { write(p, msg) } } catch (_: Exception) {}
                // A phone that joins (or rejoins) after transfer was switched on must be told too.
                if (TransferArm.armed) try { sender.execute { write(p, intArrayOf(T_ARM)) } } catch (_: Exception) {}
            }
        }
        main.post {
            if (joined) listener?.onLink(true)
            listener?.onRoster()
        }
    }

    private fun readLoop(p: Peer, myGen: Int) {
        while (active && gen == myGen) {
            val n = p.din.readUnsignedByte()
            val m = IntArray(n) { p.din.readInt() }
            if (n == 0) continue
            if (m[0] == T_HELLO) {
                if (!isHost && m.size >= 3) {
                    myIndex = m[1]
                    playerCount = m[2]
                    main.post { listener?.onRoster() }
                }
                continue
            }
            if (m[0] == T_ARM) {
                TransferArm.arm()
                continue
            }
            val from = if (isHost) p.idx else 0
            main.post { deliver(m, from) }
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
