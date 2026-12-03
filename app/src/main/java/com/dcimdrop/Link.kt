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
 * The phone hosting the hotspot listens; the phone joined to it connects to its gateway.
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
                if (socket != null) session(socket, host, myGen)
            } catch (_: Exception) {
                pause()
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                out = null
                current = null
                connected = false
            }
        }
    }

    private fun session(socket: Socket, host: Boolean, myGen: Int) {
        current = socket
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
            if (n > 0) main.post { deliver(m) }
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
