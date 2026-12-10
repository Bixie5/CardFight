package com.dcimdrop

/**
 * The relay server that lets the phones and the laptop reach each other from anywhere.
 * Leave URL empty to keep the old hotspot-only behaviour.
 *
 * URL  = your relay, e.g. "wss://cardfight-relay.onrender.com"
 * ROOM = a long secret shared by both phones and the laptop. Treat it like a password
 *        and keep the GitHub repo private, because it is stored in the app.
 */
object RelayConfig {
    const val URL = ""
    const val ROOM = ""

    val enabled: Boolean get() = URL.isNotBlank() && ROOM.length >= 12

    const val RECHECK_MS = 3 * 60_000L  // everything sent: look for new photos after this
}
