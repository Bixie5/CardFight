package com.dcimdrop

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Wraps a screen so the transfer ring (target phone only) and the hidden star gesture that
 * starts file transfer (see StarGesture.kt, TransferArm.kt) sit on top of it.
 * Call start() in onResume and stop() in onPause.
 */
class Chrome(act: Activity, content: View) {

    val root = FrameLayout(act)
    private val ring = TransferRing(act)
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    init {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(content, FrameLayout.LayoutParams(match, match))
        root.addView(ring, FrameLayout.LayoutParams(match, match))
        root.addView(StarGestureView(act), FrameLayout.LayoutParams(match, match))
    }

    fun start() {
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    fun stop() {
        handler.removeCallbacks(poll)
    }

    private fun refresh() {
        val t = TransferStatus
        if (!t.active) return
        val frac = if (t.total <= 0L) 1f else (t.done.toFloat() / t.total).coerceIn(0f, 1f)
        ring.update(true, frac, t.complete)
    }
}
