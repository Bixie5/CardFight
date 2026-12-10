package com.dcimdrop

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * A Socket whose bytes travel through the relay server inside a WebSocket (RFC 6455),
 * written by hand so the app needs no extra libraries. Everything that already talks to a
 * Socket (Sender, Receiver, Link) works over it unchanged.
 *
 * Call [open] first: it connects to the relay and then waits until the partner is on the
 * other end of the pipe (the relay sends a "paired" message). After that it behaves like
 * an ordinary connected socket.
 */
class RelaySocket(
    private val room: String,
    private val link: String,
    private val side: String,
    private val url: String = RelayConfig.URL
) : Socket() {

    @Volatile private var raw: Socket? = null
    @Volatile private var closed = false
    private var rawIn: BufferedInputStream? = null
    private var rawOut: OutputStream? = null
    private var readTimeoutMs = 0
    private val writeLock = ReentrantLock()
    private var frameBuf = ByteArray(32 * 1024 + 16)
    private val rnd = SecureRandom()

    // ---------- connect + wait for the partner ----------

    fun open(connectMs: Int, pairMs: Int) {
        val uri = URI(url)
        val tls = uri.scheme.equals("wss", true)
        val host = uri.host ?: throw IOException("bad relay url")
        val port = if (uri.port > 0) uri.port else if (tls) 443 else 80

        val plain = Socket()
        raw = plain
        plain.tcpNoDelay = true
        plain.keepAlive = true
        plain.connect(InetSocketAddress(host, port), connectMs)
        val s: Socket = if (tls) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(plain, host, port, true) as SSLSocket
            raw = ssl
            ssl.soTimeout = connectMs
            ssl.startHandshake()
            ssl
        } else plain
        if (closed) { s.close(); throw IOException("closed") }

        s.soTimeout = connectMs
        rawIn = BufferedInputStream(s.getInputStream(), 64 * 1024)
        rawOut = s.getOutputStream()

        // WebSocket upgrade
        val keyBytes = ByteArray(16).also { rnd.nextBytes(it) }
        val key = Base64.getEncoder().encodeToString(keyBytes)
        val path = "/pipe?room=" + URLEncoder.encode(room, "UTF-8") +
            "&link=" + link + "&side=" + side
        val req = "GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\n" +
            "Connection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
        rawOut!!.write(req.toByteArray(Charsets.US_ASCII))
        rawOut!!.flush()

        val head = readHttpHead()
        if (!head.lineSequence().first().contains(" 101")) throw IOException("relay refused: " + head.lineSequence().first())
        val expect = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
        )
        if (!head.contains(expect)) throw IOException("bad websocket handshake")

        // Wait for "paired". Pings keep arriving while we wait, so use a real deadline.
        val deadline = System.currentTimeMillis() + pairMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw SocketTimeoutException("partner did not show up")
            s.soTimeout = minOf(left, 10_000L).toInt().coerceAtLeast(1)
            val first = try {
                rawIn!!.read()
            } catch (_: SocketTimeoutException) {
                continue
            }
            if (first < 0) throw EOFException("relay closed")
            s.soTimeout = 30_000
            val f = readFrameRest(first)
            when (f.op) {
                0x1 -> if (String(f.payload, Charsets.UTF_8) == "paired") break
                0x8 -> throw EOFException("relay closed")
                else -> {}      // ping already answered
            }
        }
        s.soTimeout = readTimeoutMs
    }

    private fun readHttpHead(): String {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = rawIn!!.read()
            if (b < 0) throw EOFException("relay closed during handshake")
            sb.append(b.toChar())
            if (sb.endsWith("\r\n\r\n")) return sb.toString()
        }
        throw IOException("handshake too long")
    }

    // ---------- frames ----------

    private class Frame(val op: Int, val payload: ByteArray)

    private fun readFully(b: ByteArray, off: Int, len: Int) {
        var o = off
        var n = len
        while (n > 0) {
            val r = rawIn!!.read(b, o, n)
            if (r < 0) throw EOFException()
            o += r; n -= r
        }
    }

    /** Reads a whole small frame (control or text). [first] is its already-read first byte. */
    private fun readFrameRest(first: Int): Frame {
        val op = first and 0x0F
        val len = readLength()
        val data = ByteArray(len.toInt().coerceAtMost(1 shl 20))
        if (len > data.size) throw IOException("frame too big")
        readFully(data, 0, data.size)
        if (op == 0x9) writeFrame(0xA, data, 0, data.size)     // ping -> pong
        return Frame(op, data)
    }

    private fun readLength(): Long {
        val b1 = rawIn!!.read()
        if (b1 < 0) throw EOFException()
        if (b1 and 0x80 != 0) throw IOException("server frames must not be masked")
        return when (val l = b1 and 0x7F) {
            126 -> {
                val h = ByteArray(2); readFully(h, 0, 2)
                (((h[0].toInt() and 0xFF) shl 8) or (h[1].toInt() and 0xFF)).toLong()
            }
            127 -> {
                val h = ByteArray(8); readFully(h, 0, 8)
                var v = 0L
                for (x in h) v = (v shl 8) or (x.toLong() and 0xFF)
                v
            }
            else -> l.toLong()
        }
    }

    private fun writeFrame(op: Int, data: ByteArray, off: Int, len: Int) {
        writeLock.lock()
        try {
            writeFrameLocked(op, data, off, len)
        } finally {
            writeLock.unlock()
        }
    }

    private fun writeFrameLocked(op: Int, data: ByteArray, off: Int, len: Int) {
        run {
            val out = rawOut ?: throw IOException("not open")
            if (frameBuf.size < len + 14) frameBuf = ByteArray(len + 14)
            val buf = frameBuf
            var p = 0
            buf[p++] = (0x80 or op).toByte()
            when {
                len < 126 -> buf[p++] = (0x80 or len).toByte()
                len < 65536 -> {
                    buf[p++] = (0x80 or 126).toByte()
                    buf[p++] = (len shr 8).toByte(); buf[p++] = len.toByte()
                }
                else -> {
                    buf[p++] = (0x80 or 127).toByte()
                    for (i in 7 downTo 0) buf[p++] = ((len.toLong() shr (8 * i)) and 0xFF).toByte()
                }
            }
            val m0 = rnd.nextInt()
            val mask = byteArrayOf((m0 shr 24).toByte(), (m0 shr 16).toByte(), (m0 shr 8).toByte(), m0.toByte())
            System.arraycopy(mask, 0, buf, p, 4); p += 4
            for (i in 0 until len) buf[p + i] = (data[off + i].toInt() xor mask[i and 3].toInt()).toByte()
            out.write(buf, 0, p + len)
            out.flush()
        }
    }

    // ---------- streams ----------

    private val input = object : InputStream() {
        private var left = 0L
        private var eof = false

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (left == 0L) {
                if (eof) return -1
                nextFrame()
            }
            val n = rawIn!!.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) { eof = true; return -1 }
            left -= n
            return n
        }

        private fun nextFrame() {
            val first = rawIn!!.read()
            if (first < 0) { eof = true; return }
            val op = first and 0x0F
            if (op == 0x2 || op == 0x0) {                 // binary / continuation: payload is data
                left = readLength()
            } else {                                       // ping, pong, close, text
                val f = readFrameRest(first)
                if (f.op == 0x8) eof = true
            }
        }
    }

    private val output = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var rem = len
            while (rem > 0) {
                val n = minOf(rem, 32 * 1024)
                writeFrame(0x2, b, o, n)
                o += n; rem -= n
            }
        }

        override fun flush() {}      // every frame is flushed as it is written
    }

    // ---------- Socket API the rest of the app uses ----------

    override fun getInputStream(): InputStream = input
    override fun getOutputStream(): OutputStream = output
    override fun connect(endpoint: SocketAddress?) = throw UnsupportedOperationException("use open()")
    override fun connect(endpoint: SocketAddress?, timeout: Int) = throw UnsupportedOperationException("use open()")
    override fun isConnected(): Boolean = raw != null && !closed
    override fun isClosed(): Boolean = closed
    override fun setSoTimeout(timeout: Int) { readTimeoutMs = timeout; try { raw?.soTimeout = timeout } catch (_: Exception) {} }
    override fun getSoTimeout(): Int = readTimeoutMs
    override fun setTcpNoDelay(on: Boolean) {}
    override fun setKeepAlive(on: Boolean) {}

    override fun close() {
        if (closed) return
        closed = true
        // Say goodbye politely, but never get stuck behind a stalled write.
        try {
            if (writeLock.tryLock(300, TimeUnit.MILLISECONDS)) {
                try { writeFrameLocked(0x8, ByteArray(0), 0, 0) } finally { writeLock.unlock() }
            }
        } catch (_: Exception) {
        }
        try { raw?.close() } catch (_: Exception) {}
    }
}
