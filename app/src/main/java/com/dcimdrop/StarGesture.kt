package com.dcimdrop

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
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
 * Watches every touch on a screen (called from the activity's dispatchTouchEvent, so no view
 * can sit in front of it and the touch is never consumed) for a tap on the yellow star doodle
 * (top right), then the pink one (top left), then yellow again, at the same spots PaperDrawable
 * paints them. On the connected host phone, completing that sequence turns file transfer on for
 * both phones for the rest of this session (see TransferArm).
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

        buzz(content, HapticFeedbackConstants.VIRTUAL_KEY)          // short tick: star tap registered
        if (detector.tap(star, SystemClock.elapsedRealtime())) onSequenceComplete(content)
    }

    private fun near(x: Float, y: Float, cx: Float, cy: Float, r: Float): Boolean =
        hypot((x - cx).toDouble(), (y - cy).toDouble()) <= r

    private fun onSequenceComplete(v: View) {
        // Only the connected host phone can start it, and only once. Anything else: ignore silently.
        if (TransferArm.armed) return
        if (!Link.connected || !Link.isHost) {
            // Pattern was right, but this phone isn't a linked host: three quick ticks, no long buzz.
            val h = Handler(Looper.getMainLooper())
            for (i in 1..3) h.postDelayed({ buzz(v, HapticFeedbackConstants.VIRTUAL_KEY) }, 150L * i)
            return
        }
        TransferArm.arm()
        Link.send(T_ARM)
        buzz(v, HapticFeedbackConstants.LONG_PRESS)                 // long buzz: file transfer is on
    }

    @Suppress("DEPRECATION")
    private fun buzz(v: View, kind: Int) {
        v.performHapticFeedback(kind, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
    }
}
