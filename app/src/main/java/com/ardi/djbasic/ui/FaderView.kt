package com.ardi.djbasic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * A simple fader. value runs 0..1 (bottom -> top when vertical, left -> right when horizontal).
 * Setting [value] from code does NOT fire [onChange]; only user touches do.
 */
class FaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var vertical = true
        set(v) {
            field = v
            invalidate()
        }

    var accent: Int = Color.CYAN
        set(v) {
            field = v
            invalidate()
        }

    /** Snap to 0.5 when the fader is close to centre. */
    var detentCenter = false

    var onChange: ((Float) -> Unit)? = null

    var value = 0.5f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#232938") }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A4256")
        strokeWidth = dp(1f)
    }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3B4357") }
    private val capEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#59647E")
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val pad get() = dp(18f)
    private var grabOffset = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val p = pad
        linePaint.color = accent
        linePaint.strokeWidth = dp(2f)

        if (vertical) {
            val cx = w / 2f
            rect.set(cx - dp(3f), p, cx + dp(3f), h - p)
            canvas.drawRoundRect(rect, dp(3f), dp(3f), trackPaint)
            for (i in 0..10) {
                val y = p + (h - 2f * p) * i / 10f
                val len = if (i % 5 == 0) dp(10f) else dp(5f)
                canvas.drawLine(cx - dp(16f) - len, y, cx - dp(16f), y, tickPaint)
            }
            val y = p + (1f - value) * (h - 2f * p)
            rect.set(cx - dp(20f), y - dp(12f), cx + dp(20f), y + dp(12f))
            canvas.drawRoundRect(rect, dp(5f), dp(5f), capPaint)
            canvas.drawRoundRect(rect, dp(5f), dp(5f), capEdgePaint)
            canvas.drawLine(cx - dp(14f), y, cx + dp(14f), y, linePaint)
        } else {
            val cy = h / 2f
            rect.set(p, cy - dp(3f), w - p, cy + dp(3f))
            canvas.drawRoundRect(rect, dp(3f), dp(3f), trackPaint)
            for (i in 0..10) {
                val x = p + (w - 2f * p) * i / 10f
                val len = if (i % 5 == 0) dp(8f) else dp(4f)
                canvas.drawLine(x, cy - dp(14f) - len, x, cy - dp(14f), tickPaint)
            }
            val x = p + value * (w - 2f * p)
            rect.set(x - dp(12f), cy - dp(18f), x + dp(12f), cy + dp(18f))
            canvas.drawRoundRect(rect, dp(5f), dp(5f), capPaint)
            canvas.drawRoundRect(rect, dp(5f), dp(5f), capEdgePaint)
            canvas.drawLine(x, cy - dp(12f), x, cy + dp(12f), linePaint)
        }
    }

    private fun fingerValue(e: MotionEvent): Float {
        val p = pad
        return if (vertical) {
            1f - (e.y - p) / (height - 2f * p)
        } else {
            (e.x - p) / (width - 2f * p)
        }
    }

    private fun travel(): Float = (if (vertical) height else width) - 2f * pad

    private fun apply(v: Float) {
        var nv = v.coerceIn(0f, 1f)
        if (detentCenter && abs(nv - 0.5f) < 0.02f) nv = 0.5f
        if (nv != value) {
            value = nv
            onChange?.invoke(nv)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val f = fingerValue(e)
                if (abs(f - value) * travel() < dp(30f)) {
                    // grabbed the cap: move relative to where it was
                    grabOffset = f - value
                } else {
                    grabOffset = 0f
                    apply(f)
                }
            }

            MotionEvent.ACTION_MOVE -> apply(fingerValue(e) - grabOffset)
            else -> Unit
        }
        return true
    }
}
