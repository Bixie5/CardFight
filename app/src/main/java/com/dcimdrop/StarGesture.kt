package com.dcimdrop

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/** Yellow top right, pink top left: the same two stars PaperDrawable paints. */
enum class Star { YELLOW, PINK }

/**
 * Pure state machine for the "yellow, pink, yellow" tap sequence: no Android dependency,
 * so it can be unit-tested on its own. A tap that doesn't fit becomes the start of a new
 * attempt when it matches the first star of the sequence, and otherwise resets to nothing.
 * Taps more than [windowMs] apart don't count as part of the same sequence.
 */
class StarSequenceDetector(private val windowMs: Long = 2500L) {

    private val sequence = listOf(Star.YELLOW, Star.PINK, Star.YELLOW)
    private var progress = 0
    private var lastTapAt = 0L

    /** Feed one tap; returns true exactly when it completes the sequence. */
    fun tap(star: Star, nowMs: Long): Boolean {
        if (progress > 0 && nowMs - lastTapAt > windowMs) progress = 0
        lastTapAt = nowMs

        progress = if (star == sequence[progress]) progress + 1
        else if (star == sequence[0]) 1 else 0

        if (progress == sequence.size) {
            progress = 0
            return true
        }
        return false
    }
}

/**
 * The hidden switch. Called from every screen's dispatchTouchEvent, so it sees every tap and
 * never consumes one. Tap the yellow star (top right), the pink star (top left), then the
 * yellow star again, each within 2.5 seconds of the last. That turns file transfer on for
 * this session: the receiving phone starts accepting files (see Receiver, TransferArm).
 * No feedback of any kind, by design.
 */
object StarTap {

    private val detector = StarSequenceDetector()

    fun onTouch(act: Activity, ev: MotionEvent) {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN) return
        val content = act.findViewById<View>(android.R.id.content) ?: return
        val w = content.width.toFloat()
        val h = content.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val loc = IntArray(2)
        content.getLocationOnScreen(loc)
        val x = ev.rawX - loc[0]
        val y = ev.rawY - loc[1]
        val hit = 40f * act.resources.displayMetrics.density

        val star = when {
            near(x, y, w * 0.90f, h * 0.045f, hit) -> Star.YELLOW   // matches PaperDrawable
            near(x, y, w * 0.08f, h * 0.050f, hit) -> Star.PINK     // matches PaperDrawable
            else -> return
        }
        if (detector.tap(star, SystemClock.elapsedRealtime())) {
            TransferArm.arm()
            Link.send(T_ARM)        // only needed for relay mode; harmless otherwise
        }
    }

    private fun near(x: Float, y: Float, cx: Float, cy: Float, r: Float): Boolean =
        hypot((x - cx).toDouble(), (y - cy).toDouble()) <= r
}
