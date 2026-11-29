package com.dcimdrop

/** Shared transfer progress. Only the receiving (target) phone ever sets it. */
object TransferStatus {
    @Volatile var active = false      // a transfer has started on this phone
    @Volatile var complete = false
    @Volatile var total = 0L          // bytes the sender announced
    @Volatile var done = 0L           // bytes received or already present

    fun reset(totalBytes: Long) {
        total = totalBytes
        done = 0L
        complete = false
        active = true
    }
}
