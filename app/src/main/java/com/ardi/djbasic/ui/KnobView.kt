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
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Rotary knob. value runs 0..1, 0.5 is the centre detent. Drag up/down to turn.
 * Setting [value] from code does NOT fire [onChange]; only user touches do.
 */
class KnobView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var accent: Int = Color.CYAN
        set(v) {
            field = v
            invalidate()
        }

    var onChange: ((Float) -> Unit)? = null

    /** Snap to the centre (0.5) when close. Turn off for level knobs. */
    var detent = true

    var value = 0.5f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#232938")
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2C3345") }
    private val pointerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private var lastY = 0f
    private var raw = 0.5f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - dp(4f)
        if (r <= 0f) return

        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, 135f, 270f, false, trackPaint)
        arcPaint.color = accent
        canvas.drawArc(rect, 270f, 270f * value - 135f, false, arcPaint)

        canvas.drawCircle(cx, cy, r - dp(7f), bodyPaint)

        val a = Math.toRadians((135f + 270f * value).toDouble())
        val x1 = cx + (cos(a) * (r - dp(15f))).toFloat()
        val y1 = cy + (sin(a) * (r - dp(15f))).toFloat()
        val x2 = cx + (cos(a) * (r - dp(8f))).toFloat()
        val y2 = cy + (sin(a) * (r - dp(8f))).toFloat()
        canvas.drawLine(x1, y1, x2, y2, pointerPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastY = e.y
                raw = value
            }

            MotionEvent.ACTION_MOVE -> {
                val dy = lastY - e.y
                lastY = e.y
                // accumulate unsnapped so the centre detent doesn't swallow slow drags
                raw = (raw + dy / dp(150f)).coerceIn(0f, 1f)
                var nv = raw
                if (detent && abs(nv - 0.5f) < 0.02f) nv = 0.5f
                if (nv != value) {
                    value = nv
                    onChange?.invoke(nv)
                }
            }

            else -> Unit
        }
        return true
    }
}
