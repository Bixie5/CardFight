package com.dcimdrop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Tiny crayon ring on the paper, just below the pink star (top-left) and the same
 * size as the yellow circle doodle. Fills clockwise while receiving; is drawn in the star's pink with no
 * background track, and ends as a full circle when the transfer is complete. Draws nothing on the sending phone.
 */
class TransferRing(ctx: Context) : View(ctx) {

    private val d = resources.displayMetrics.density
    private var shown = false
    private var frac = 0f
    private var done = false

    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * d
    }
    private val pen2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.5f * d
        alpha = 160
    }

    fun update(show: Boolean, fraction: Float, complete: Boolean) {
        if (show == shown && fraction == frac && complete == done) return
        shown = show
        frac = fraction
        done = complete
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (!shown) return
        val cx = width * 0.08f                  // same x as the pink star
        val cy = height * 0.05f + 30f * d       // just under it
        val r = 7f * d                          // same size as the yellow circle

        // Same pink as the star doodle, for both in-progress and complete.
        val color = 0xFFF06292.toInt()
        pen.color = color
        pen2.color = Crayon.shade(color, 0.75f)
        pen2.alpha = 160

        // No background track: the ring is simply drawn from nothing up to a full circle.
        val sweep = if (done) 360f else 360f * frac
        if (sweep > 0f) {
            c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, sweep, false, pen)
            c.drawArc(
                RectF(cx - r + 0.6f * d, cy - r + 0.5f * d, cx + r + 0.6f * d, cy + r + 0.5f * d),
                -90f, sweep, false, pen2
            )
        }
    }
}
