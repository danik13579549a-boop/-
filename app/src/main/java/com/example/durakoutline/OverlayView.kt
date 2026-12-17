package com.example.durakoutline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.DashPathEffect
import android.graphics.Path
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Прозрачный слой поверх всех окон, рисует рамки вокруг найденных карт. */
class OverlayView(ctx: Context) : View(ctx) {
    private var boxes: List<CardBox> = emptyList()
    private var color = Color.GREEN
    private var lineDp = 4
    private var dashed = false
    private var trump = ""

    private val path = Path()
    private var sel: FloatArray? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xAA00E676.toInt()
    }
    private val density = ctx.resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14 * density
    }

    fun set(b: List<CardBox>, color: Int, lineDp: Int, dashed: Boolean, trump: String) {
        this.boxes = b
        this.color = color
        this.lineDp = lineDp
        this.dashed = dashed
        this.trump = trump
        invalidate()
    }

    /** Выбранный пальцем объект: заливается зелёным с небольшой прозрачностью. */
    fun setSelected(p: FloatArray?) {
        sel = p
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val sw = lineDp * density

        for (b in boxes) {
            val main = trump.isEmpty() || b.suit == trump
            val s = if (main) sw else density
            stroke.strokeWidth = s
            stroke.color = if (main) color else Color.GRAY
            stroke.pathEffect = if (dashed && main) DashPathEffect(floatArrayOf(s * 3, s * 2), 0f) else CornerPathEffect(s * 2)

            val r = RectF(b.x * w, b.y * h, (b.x + b.w) * w, (b.y + b.h) * h)
            val p = b.pts
            if (p != null) {
                path.reset()
                path.moveTo(p[0] * w, p[1] * h)
                for (i in 1..3) path.lineTo(p[i * 2] * w, p[i * 2 + 1] * h)
                path.close()
                canvas.drawPath(path, stroke)
            } else {
                r.inset(-s, -s)
                val rad = minOf(r.width(), r.height()) * 0.08f
                canvas.drawRoundRect(r, rad, rad, stroke)
            }

            if (b.label.isNotEmpty()) {
                val tw = textPaint.measureText(b.label) + 8 * density
                val th = 22 * density
                val top = maxOf(0f, r.top - th)
                canvas.drawRect(r.left, top, r.left + tw, top + th, bg)
                canvas.drawText(b.label, r.left + 4 * density, top + th * 0.72f, textPaint)
            }
        }

        val p = sel
        if (p != null && p.size >= 6) {
            val n = p.size / 2
            path.reset()
            path.moveTo(p[0] * w, p[1] * h)
            for (i in 1 until n) path.lineTo(p[i * 2] * w, p[i * 2 + 1] * h)
            path.close()
            canvas.drawPath(path, fill)
            stroke.strokeWidth = 3 * density
            stroke.color = 0xFF00E676.toInt()
            stroke.pathEffect = CornerPathEffect(6 * density)
            canvas.drawPath(path, stroke)
        }
    }
}
