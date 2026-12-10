package com.dcimdrop

import android.content.Context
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
 * Invisible overlay watching for a tap on the yellow star doodle (top right), then the
 * pink one (top left), then yellow again, at the same spots PaperDrawable paints them.
 * On the host phone, completing that sequence turns file transfer on for both phones for
 * the rest of this session (see TransferArm). A tap anywhere else on the screen is ignored
 * here and passes straight through to whatever is underneath, so this never gets in the
 * way of playing.
 */
class StarGestureView(ctx: Context) : View(ctx) {

    private val detector = StarSequenceDetector()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_DOWN) return false
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return false
        val hit = 30f * resources.displayMetrics.density

        val star = when {
            near(event.x, event.y, w * 0.90f, h * 0.045f, hit) -> Star.YELLOW   // matches PaperDrawable
            near(event.x, event.y, w * 0.08f, h * 0.050f, hit) -> Star.PINK     // matches PaperDrawable
            else -> return false
        }

        buzz(HapticFeedbackConstants.VIRTUAL_KEY)          // a short tick: this star tap was registered
        if (detector.tap(star, SystemClock.elapsedRealtime())) onSequenceComplete()
        return true
    }

    private fun near(x: Float, y: Float, cx: Float, cy: Float, r: Float): Boolean =
        hypot((x - cx).toDouble(), (y - cy).toDouble()) <= r

    private fun onSequenceComplete() {
        // Only the connected host phone can start it, and only once. Anything else: ignore silently.
        if (!Link.connected || !Link.isHost || TransferArm.armed) return
        TransferArm.arm()
        Link.send(T_ARM)
        buzz(HapticFeedbackConstants.LONG_PRESS)           // a long buzz: file transfer is now on
    }

    @Suppress("DEPRECATION")
    private fun buzz(kind: Int) {
        performHapticFeedback(kind, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
    }
}
