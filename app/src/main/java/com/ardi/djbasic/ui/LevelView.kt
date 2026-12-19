package com.ardi.djbasic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** Vertical LED-style level meter. level runs 0..1. */
class LevelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var level = 0f
        set(v) {
            val nv = v.coerceIn(0f, 1f)
            if (nv != field) {
                field = nv
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val segments = 14

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 2f
        val segH = (h - gap * (segments - 1)) / segments
        if (segH <= 0f) return
        val lit = (level * segments + 0.5f).toInt()
        for (i in 0 until segments) {
            val y = h - (i + 1) * segH - i * gap
            val on = i < lit
            paint.color = when {
                !on -> Color.parseColor("#1D2230")
                i >= 12 -> Color.parseColor("#FF4D4D")
                i >= 9 -> Color.parseColor("#FFC93C")
                else -> Color.parseColor("#3CE08A")
            }
            canvas.drawRect(0f, y, w, y + segH, paint)
        }
    }
}
