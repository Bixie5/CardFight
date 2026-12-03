package com.dcimdrop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Tiny ring on the paper, just below the pink star (top-left) and the same size as the
 * yellow circle doodle. One pink line (0x99F06292) is drawn clockwise from the top as
 * files arrive and closes into a full circle when the transfer is complete.
 * No background track, no second line. Draws nothing on the sending phone.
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
        color = 0x99F06292.toInt()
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

        val sweep = if (done) 360f else 360f * frac
        if (sweep > 0f) {
            c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, sweep, false, pen)
        }
    }
}
