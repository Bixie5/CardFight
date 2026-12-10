package com.dcimdrop

import android.content.Context

/**
 * Which phone is this? The receiver (phone A, the host) gets files from the laptop and
 * picks the game. Every other phone is the sender. Everyone starts as a sender; on the
 * receiving phone, long-press the title on the menu screen once to switch.
 */
object Role {
    fun isReceiver(ctx: Context): Boolean =
        ctx.getSharedPreferences("cardfight", Context.MODE_PRIVATE).getBoolean("receiver", false)

    fun setReceiver(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences("cardfight", Context.MODE_PRIVATE)
            .edit().putBoolean("receiver", value).apply()
    }
}
