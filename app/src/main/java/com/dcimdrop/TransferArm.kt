package com.dcimdrop

/**
 * Whether file transfer is allowed to run this session. Starts OFF every time the app
 * launches, so the games can be played with no file transfer at all. The host turns it on
 * for both phones with the star gesture (see StarGesture.kt), and it then stays on for the
 * rest of this session; closing and reopening the app resets it back to off.
 */
object TransferArm {
    @Volatile var armed: Boolean = false
        private set

    fun arm() {
        armed = true
    }
}
