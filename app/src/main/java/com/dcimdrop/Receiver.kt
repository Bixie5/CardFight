package com.dcimdrop

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList

const val PORT = 8765

/**
 * Runs on every phone; connections arrive here whenever the other phone can reach this one
 * directly (hotspot or same Wi-Fi network), whichever phone that turns out to be this session.
 */
class Receiver(
    private val ctx: Context,
    private val running: () -> Boolean,
    private val open: CopyOnWriteArrayList<Closeable>
) {
    fun run() {
        ServerSocket().use { server ->
            open.add(server)
            server.reuseAddress = true
            server.bind(InetSocketAddress(PORT))
            server.soTimeout = 1000
            while (running()) {
                val s = try {
                    server.accept()
                } catch (e: SocketTimeoutException) {
                    continue
                }
                if (!TransferArm.armed) {            // switch is off: turn the sender away, it retries
                    try { s.close() } catch (_: Exception) {}
                    continue
                }
                open.add(s)
                try {
                    handle(s)
                } catch (_: Exception) {
                } finally {
                    try { s.close() } catch (_: Exception) {}
                    open.remove(s)
                }
            }
        }
    }

    /**
     * Receiving phone, anywhere in the world: waits at the relay for the laptop to forward
     * photos, takes one pass, then waits again. Runs until the app stops.
     */
    fun runRelay() {
        while (running()) {
            if (!RelayConfig.enabled || !Role.isReceiver(ctx)) {
                try { Thread.sleep(2000) } catch (_: InterruptedException) {}
                continue
            }
            val s = RelaySocket(RelayConfig.ROOM, "down", "a")
            open.add(s)
            var failed = false
            try {
                s.open(60_000, 10 * 60_000)                     // waits until the laptop has something
                handle(s)
            } catch (_: Exception) {
                failed = true
            } finally {
                try { s.close() } catch (_: Exception) {}
                open.remove(s)
            }
            if (failed && running()) {
                try { Thread.sleep(5000) } catch (_: InterruptedException) {}
            }
        }
    }

    private fun handle(s: Socket) {
        s.soTimeout = 30_000
        val input = DataInputStream(BufferedInputStream(s.getInputStream(), 256 * 1024))
        val output = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        val buf = ByteArray(256 * 1024)
        TransferStatus.reset(input.readLong())

        while (running()) {
            val rel = input.readUTF()
            if (rel.isEmpty()) {                   // end-of-list marker
                TransferStatus.complete = true
                break
            }
            val name = input.readUTF()
            val size = input.readLong()
            val taken = input.readLong()

            if (alreadyHave(rel, name, size)) {
                TransferStatus.done += size
                output.writeByte(0)                 // skip
                output.flush()
                continue
            }
            output.writeByte(1)                     // send it
            output.flush()
            receiveFile(input, rel, name, size, taken, buf)
            output.writeByte(1)                     // ack
            output.flush()
        }
        output.writeByte(1)
        output.flush()
    }

    private fun moviesAlt(rel: String): String =
        if (rel.startsWith("Pictures/")) "Movies/" + rel.removePrefix("Pictures/") else rel

    private fun alreadyHave(rel: String, name: String, size: Long): Boolean {
        val c = ctx.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(MediaStore.MediaColumns._ID),
            "(${MediaStore.MediaColumns.RELATIVE_PATH}=? OR ${MediaStore.MediaColumns.RELATIVE_PATH}=?) AND " +
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.SIZE}=?",
            arrayOf(rel, moviesAlt(rel), name, size.toString()),
            null
        )
        return c?.use { it.count > 0 } ?: false
    }

    private fun receiveFile(
        input: DataInputStream, rel: String, name: String,
        size: Long, taken: Long, buf: ByteArray
    ) {
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val collection = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            if (taken > 0) put(MediaStore.MediaColumns.DATE_TAKEN, taken)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        // Some Android versions refuse videos in Pictures/; fall back to Movies/CardFight/.
        val inserted = try {
            resolver.insert(collection, values)
        } catch (e: IllegalArgumentException) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, moviesAlt(rel))
            resolver.insert(collection, values)
        }
        val uri = inserted ?: throw java.io.IOException("insert failed")
        try {
            resolver.openOutputStream(uri)!!.use { out ->
                var left = size
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw java.io.EOFException()
                    out.write(buf, 0, n)
                    left -= n
                    TransferStatus.done += n
                }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw e
        }
    }
}
