package com.dcimdrop

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Palette + font for the crayon look. */
object Crayon {
    val font: Typeface = Typeface.create("casual", Typeface.BOLD)

    val INK = 0xFF3E2723.toInt()
    val RED = 0xFFEF5350.toInt()
    val ORANGE = 0xFFFFA726.toInt()
    val YELLOW = 0xFFFFEE58.toInt()
    val GREEN = 0xFF66BB6A.toInt()
    val BLUE = 0xFF42A5F5.toInt()
    val PURPLE = 0xFFAB47BC.toInt()
    val GREY = 0xFFBDBDBD.toInt()
    val PINK = 0xFFFFCDD2.toInt()
    val MINT = 0xFFC8E6C9.toInt()
    val WHITE = 0xFFFFFFFF.toInt()

    fun cardColor(card: Card): Int = when (card) {
        Card.ATTACK -> RED
        Card.DEFEND -> BLUE
        Card.HEAL -> GREEN
    }

    fun shade(c: Int, f: Float): Int =
        Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())
}

/**
 * A wobbly, hand-coloured box: crayon hatching for the fill and a double,
 * slightly shaky outline. Shapes are seeded so they never jiggle between redraws.
 */
class CrayonDrawable(
    private val d: Float,                 // screen density
    private val fill: Int,
    private val seed: Long = 1L,
    private val thickDp: Float = 3f,
    private val hatch: Boolean = true,
    private val radiusDp: Float = 14f
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fill
    }
    private val hatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f * d
        color = Crayon.shade(fill, 0.78f)
        alpha = 110
    }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Crayon.INK
    }

    private var body = Path()
    private var outline = Path()
    private var hatchLines = FloatArray(0)

    override fun onBoundsChange(b: Rect) {
        val rnd = Random(seed)
        val inset = thickDp * d * 1.6f
        val l = b.left + inset
        val t = b.top + inset
        val r = b.right - inset
        val bt = b.bottom - inset
        if (r <= l || bt <= t) return

        body = wobbly(rnd, l, t, r, bt, 1.8f * d)
        outline = wobbly(rnd, l, t, r, bt, 2.6f * d)

        val lines = ArrayList<Float>()
        val h = bt - t
        val spacing = 8f * d
        var x = l - h
        while (x < r) {
            val jx = (rnd.nextFloat() - 0.5f) * 2f * d
            lines.add(x + jx); lines.add(bt)
            lines.add(x + h * 0.9f + jx); lines.add(t)
            x += spacing
        }
        hatchLines = lines.toFloatArray()
    }

    private fun wobbly(rnd: Random, l: Float, t: Float, r: Float, b: Float, jitter: Float): Path {
        val rad = min(radiusDp * d, min(r - l, b - t) / 2f)
        val pts = ArrayList<PointF>()
        fun edge(x0: Float, y0: Float, x1: Float, y1: Float) {
            val n = max(1, (hypot(x1 - x0, y1 - y0) / (40f * d)).toInt())
            for (i in 0 until n) {
                val f = i / n.toFloat()
                pts.add(PointF(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f))
            }
        }
        edge(l + rad, t, r - rad, t)
        edge(r - rad, t, r, t + rad)
        edge(r, t + rad, r, b - rad)
        edge(r, b - rad, r - rad, b)
        edge(r - rad, b, l + rad, b)
        edge(l + rad, b, l, b - rad)
        edge(l, b - rad, l, t + rad)
        edge(l, t + rad, l + rad, t)
        for (p in pts) {
            p.x += (rnd.nextFloat() - 0.5f) * 2f * jitter
            p.y += (rnd.nextFloat() - 0.5f) * 2f * jitter
        }
        val path = Path()
        val n = pts.size
        val start = PointF((pts[n - 1].x + pts[0].x) / 2f, (pts[n - 1].y + pts[0].y) / 2f)
        path.moveTo(start.x, start.y)
        for (i in 0 until n) {
            val c = pts[i]
            val nx = pts[(i + 1) % n]
            path.quadTo(c.x, c.y, (c.x + nx.x) / 2f, (c.y + nx.y) / 2f)
        }
        path.close()
        return path
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.drawPath(body, fillPaint)
        if (hatch) {
            canvas.save()
            canvas.clipPath(body)
            canvas.drawLines(hatchLines, hatchPaint)
            canvas.restore()
        }
        inkPaint.strokeWidth = thickDp * d
        inkPaint.alpha = 255
        canvas.drawPath(body, inkPaint)
        inkPaint.strokeWidth = thickDp * d * 0.55f
        inkPaint.alpha = 170
        canvas.drawPath(outline, inkPaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Cream notebook paper with wavy blue lines and a few crayon doodles. */
class PaperDrawable(private val d: Float) : Drawable() {

    private val bg = Paint().apply { color = 0xFFFFF6DC.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.5f * d
        color = 0x4490CAF9
    }
    private val doodle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3f * d
    }

    override fun draw(c: Canvas) {
        val b = bounds
        c.drawRect(b, bg)

        val rnd = Random(7)
        var y = b.top + 56f * d
        while (y < b.bottom) {
            val p = Path()
            var x = b.left.toFloat()
            p.moveTo(x, y)
            while (x < b.right) {
                x += 40f * d
                p.quadTo(x - 20f * d, y + (rnd.nextFloat() - 0.5f) * 6f * d, x, y)
            }
            c.drawPath(p, line)
            y += 44f * d
        }

        val w = b.width().toFloat()
        val h = b.height().toFloat()
        star(c, b.left + w * 0.90f, b.top + h * 0.045f, 15f * d, 0x99FFB300.toInt())
        star(c, b.left + w * 0.08f, b.top + h * 0.050f, 11f * d, 0x99F06292.toInt())
        star(c, b.left + w * 0.94f, b.top + h * 0.60f, 12f * d, 0x9942A5F5.toInt())
        star(c, b.left + w * 0.05f, b.top + h * 0.40f, 10f * d, 0x9966BB6A.toInt())
        doodle.color = 0x99FFA726.toInt()
        c.drawCircle(b.left + w * 0.82f, b.top + h * 0.045f, 7f * d, doodle)
    }

    private fun star(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val path = Path()
        for (k in 0..5) {
            val a = Math.toRadians(-90.0 + k * 144.0)
            val x = cx + (r * cos(a)).toFloat()
            val y = cy + (r * sin(a)).toFloat()
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        doodle.color = color
        c.drawPath(path, doodle)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
