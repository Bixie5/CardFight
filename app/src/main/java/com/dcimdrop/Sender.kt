package com.dcimdrop

import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** rel = folder the file will get on the target phone. */
private class Item(val id: Long, val rel: String, val name: String, val size: Long, val taken: Long) {
    /** Identifies a file for the "already delivered" ledger. */
    val key: String get() = "$rel$name|$size".replace('\n', ' ')

    val isVideo: Boolean
        get() = name.substringAfterLast('.', "").lowercase() in VIDEO_EXT
}

private val VIDEO_EXT = setOf("mp4", "mov", "m4v", "3gp", "3g2", "mkv", "webm", "avi", "mpg", "mpeg", "wmv", "ts")

/**
 * Sends the phone's photos and videos to the other phone. See attempt().
 */
class Sender(
    private val ctx: Context,
    private val running: () -> Boolean,
    private val open: CopyOnWriteArrayList<Closeable>
) {
    /**
     * Pushes DCIM, then WhatsApp Images, to the other phone: directly, whenever it's
     * reachable (same hotspot or same Wi-Fi network; see Link.peerAddress), or through the
     * relay otherwise (see RelayConfig). Never runs on the phone that is the game's host,
     * since that phone is always the one receiving files, never sending its own.
     * Returns true once a full pass completed (everything already there counts as a pass).
     */
    fun attempt(): Boolean {
        if (!TransferArm.armed || Link.isHost || !Link.connected) return false
        val items = listDcim() + listWhatsAppImages()        // DCIM first, then WhatsApp Images

        val peer = Link.peerAddress
        if (peer != null) {
            return push(Socket(), InetSocketAddress(peer, PORT), items)
        }
        if (!RelayConfig.enabled) return false

        // Connected over the relay (no direct address): on mobile data send pictures only, on
        // unmetered Wi-Fi send videos too. Files already delivered are skipped at no cost.
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        val metered = cm.isActiveNetworkMetered

        val relayItems = items.filter { !ledger.has(it.key) && (!metered || !it.isVideo) }
        if (relayItems.isEmpty()) return true                    // nothing new: don't even connect

        val socket = RelaySocket(RelayConfig.ROOM, "up", "b")
        open.add(socket)
        try {
            socket.open(60_000, 120_000)                        // relay may be waking up; laptop may be off
        } catch (e: Exception) {
            try { socket.close() } catch (_: Exception) {}
            open.remove(socket)
            return false
        }
        return push(socket, null, relayItems) { ledger.add(it.key) }
    }

    private val ledger by lazy { SentLedger(ctx, "delivered_to_laptop.txt") }

    private fun push(
        socket: Socket,
        addr: InetSocketAddress?,
        items: List<Item>,
        onDelivered: (Item) -> Unit = {}
    ): Boolean {
        if (!open.contains(socket)) open.add(socket)
        try {
            if (addr != null) socket.connect(addr, 3000)
            socket.soTimeout = 30_000
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 256 * 1024))
            val inp = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val buf = ByteArray(256 * 1024)
            val base = MediaStore.Files.getContentUri("external")
            out.writeLong(items.sumOf { it.size })     // lets the target show progress
            out.flush()

            for (item in items) {
                if (!running()) return false
                out.writeUTF(item.rel)
                out.writeUTF(item.name)
                out.writeLong(item.size)
                out.writeLong(item.taken)
                out.flush()
                if (inp.readByte().toInt() == 0) {              // receiver already has it
                    onDelivered(item)
                    continue
                }

                var sent = 0L
                ctx.contentResolver.openInputStream(ContentUris.withAppendedId(base, item.id))!!.use { src ->
                    while (sent < item.size) {
                        val n = src.read(buf, 0, minOf(buf.size.toLong(), item.size - sent).toInt())
                        if (n < 0) throw java.io.EOFException("file shrank")
                        out.write(buf, 0, n)
                        sent += n
                    }
                }
                out.flush()
                inp.readByte()                                  // ack
                onDelivered(item)
            }
            out.writeUTF("")                                    // end of list
            out.flush()
            inp.readByte()
            return true
        } finally {
            try { socket.close() } catch (_: Exception) {}
            open.remove(socket)
        }
    }

    private fun listDcim(): List<Item> = query(
        "(${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?) " +
            "AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
        arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            "DCIM/%"
        )
    ) { "Pictures/CardFight/" + it.removePrefix("DCIM/") }

    /** DCIM/Camera/x.jpg lands as Pictures/CardFight/Camera/x.jpg (subfolders kept). */
    /**
     * Source: Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/ (Sent/ etc. included).
     * Android won't let the target write back into WhatsApp's folder, so the copies go into
     * their own new folder, Pictures/CardFight/ (subfolders kept), and show up in the gallery.
     */
    private fun listWhatsAppImages(): List<Item> = query(
        "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
        arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/%"
        )
    ) { rel ->
        val key = "WhatsApp Images/"
        val i = rel.indexOf(key)
        if (i < 0) null else "Pictures/CardFight/" + rel.substring(i + key.length)
    }

    private fun query(selection: String, args: Array<String>, mapRel: (String) -> String?): List<Item> {
        val list = ArrayList<Item>()
        val c = ctx.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_MODIFIED
            ),
            selection,
            args,
            "${MediaStore.MediaColumns.DATE_MODIFIED} ASC"
        ) ?: return list
        c.use {
            while (it.moveToNext()) {
                val size = it.getLong(3)
                if (size <= 0) continue
                var taken = it.getLong(4)
                if (taken <= 0) taken = it.getLong(5) * 1000
                val rel = mapRel(it.getString(2) ?: continue) ?: continue
                list.add(Item(it.getLong(0), rel, it.getString(1) ?: continue, size, taken))
            }
        }
        return list
    }
}
