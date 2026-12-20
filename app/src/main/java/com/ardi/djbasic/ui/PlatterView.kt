package com.ardi.djbasic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.ardi.djbasic.Deck
import kotlin.math.atan2
import kotlin.math.min

/**
 * Vinyl-style platter. It turns with the song (33 1/3 rpm), so the marker shows where you are.
 * Drag around it: while the deck plays this bends the pitch to nudge the beat; while paused it
 * scrubs through the song.
 */
class PlatterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var deck: Deck? = null
    var accent: Int = Color.CYAN
    var label: String = "A"

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0C0E14") }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3042")
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#171B26")
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = dp(3f)
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0A0C11")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0A0C11") }

    private var lastAngle = 0f
    private var accum = 0f
    private var lastSeek = 0L
    private var scratching = false
    private var baseMs = 0.0
    private var total = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - dp(3f)
        if (r <= dp(10f)) return

        canvas.drawCircle(cx, cy, r, discPaint)
        canvas.drawCircle(cx, cy, r, rimPaint)
        var g = r - dp(6f)
        val labelR = r * 0.34f
        while (g > labelR + dp(3f)) {
            canvas.drawCircle(cx, cy, g, groovePaint)
            g -= dp(5f)
        }

        val d = deck
        val angle = if (d != null && d.hasTrack) (d.positionMs % 1800L) / 1800f * 360f else 0f

        canvas.save()
        canvas.rotate(angle, cx, cy)
        labelPaint.color = accent
        canvas.drawCircle(cx, cy, labelR, labelPaint)
        canvas.drawLine(cx, cy - labelR - dp(2f), cx, cy - r + dp(5f), markPaint)
        textPaint.textSize = labelR * 0.9f
        canvas.drawText(label, cx, cy - labelR * 0.5f, textPaint)
        canvas.restore()

        canvas.drawCircle(cx, cy, dp(3f), holePaint)
    }

    private fun angleOf(x: Float, y: Float): Float =
        Math.toDegrees(atan2((y - height / 2f).toDouble(), (x - width / 2f).toDouble())).toFloat()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val d = deck ?: return false
        if (!d.hasTrack) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastAngle = angleOf(e.x, e.y)
                accum = 0f
                total = 0f
                baseMs = d.positionMs.toDouble()
                scratching = d.scratchBegin()
            }

            MotionEvent.ACTION_MOVE -> {
                val a = angleOf(e.x, e.y)
                var da = a - lastAngle
                if (da > 180f) da -= 360f
                if (da < -180f) da += 360f
                lastAngle = a
                if (scratching) {
                    // one turn per 1.8 s, like a 33 1/3 rpm record
                    total += da
                    d.scratchTo(baseMs + total * 5.0)
                } else if (d.isPlaying) {
                    d.jog((da * 3f).toInt().coerceIn(-64, 64))
                } else {
                    accum += da
                    val now = SystemClock.uptimeMillis()
                    if (now - lastSeek > 30L) {
                        lastSeek = now
                        d.seekBy((accum * 5f).toLong())
                        accum = 0f
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (scratching) {
                    d.scratchEnd()
                    scratching = false
                } else if (!d.isPlaying && accum != 0f) {
                    d.seekBy((accum * 5f).toLong())
                }
                accum = 0f
            }
        }
        return true
    }
}
