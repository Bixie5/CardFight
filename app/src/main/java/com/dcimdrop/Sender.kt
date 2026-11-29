package com.dcimdrop

import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.MediaStore
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** rel = folder the file will get on the target phone. */
private class Item(val id: Long, val rel: String, val name: String, val size: Long, val taken: Long)

/**
 * Looks for a Wi-Fi network (the hotspot) and pushes DCIM, then WhatsApp Images,
 * to its gateway, which is the phone hosting the hotspot.
 * Returns true when a full pass completed.
 */
class Sender(
    private val ctx: Context,
    private val running: () -> Boolean,
    private val open: CopyOnWriteArrayList<Closeable>
) {
    fun tryOnce(): Boolean {
        val (network, gateway) = findHotspotGateway() ?: return false
        val items = listDcim() + listWhatsAppImages()           // DCIM first, then WhatsApp Images
        val socket = network.socketFactory.createSocket()
        open.add(socket)
        try {
            socket.connect(InetSocketAddress(gateway, PORT), 3000)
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
                if (inp.readByte().toInt() == 0) continue       // receiver already has it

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

    @Suppress("DEPRECATION")
    private fun findHotspotGateway(): Pair<Network, InetAddress>? {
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
