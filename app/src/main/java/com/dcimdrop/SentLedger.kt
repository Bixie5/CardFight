package com.dcimdrop

import android.content.Context
import java.io.File

/**
 * Remembers which files were already delivered, so a later pass can skip them without
 * asking the far end about each one (every question would cost a round trip over the internet).
 */
class SentLedger(ctx: Context, name: String) {
    private val file = File(ctx.filesDir, name)
    private val keys = HashSet<String>()

    init {
        try {
            if (file.exists()) file.forEachLine { keys.add(it) }
        } catch (_: Exception) {
        }
    }

    @Synchronized fun has(key: String): Boolean = key in keys

    @Synchronized fun add(key: String) {
        if (keys.add(key)) {
            try { file.appendText(key + "\n") } catch (_: Exception) {}
        }
    }
}
