package com.ardi.djbasic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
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

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val platterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E2535")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(3f)
    }
    private val progPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(3f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vinylPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.parseColor("#66000000")
    }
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
    private val arcRect = RectF()

    private var lastAngle = 0f
    private var accum = 0f
    private var lastSeek = 0L
    private var scratching = false
    private var baseMs = 0.0
    private var total = 0f
    private var builtFor = -1f
    private var builtSize = 0
    private var builtAccent = 0

    private fun build(cx: Float, cy: Float, r: Float) {
        builtFor = r
        builtSize = width * 100000 + height
        builtAccent = accent
        glowPaint.shader = RadialGradient(
            cx, cy, r + dp(10f),
            intArrayOf(0x00000000, (accent and 0x00FFFFFF) or 0x66000000, 0x00000000),
            floatArrayOf(0.80f, 0.90f, 1f),
            Shader.TileMode.CLAMP,
        )
        platterPaint.shader = RadialGradient(
            cx, cy, r,
            intArrayOf(Color.parseColor("#232A3A"), Color.parseColor("#12161F"), Color.parseColor("#0A0C12")),
            floatArrayOf(0.7f, 0.93f, 1f),
            Shader.TileMode.CLAMP,
        )
        vinylPaint.shader = RadialGradient(
            cx, cy, r * 0.86f,
            intArrayOf(Color.parseColor("#1B1F2B"), Color.parseColor("#0D1016"), Color.parseColor("#06070A")),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        val sheen = intArrayOf(
            0x00FFFFFF, 0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF, 0x00FFFFFF,
        )
        sheenPaint.shader = SweepGradient(
            cx, cy, sheen,
            floatArrayOf(0f, 0.08f, 0.14f, 0.20f, 0.5f, 0.58f, 0.64f, 0.70f, 1f),
        )
        val light = (accent and 0x00FFFFFF) or 0xFF000000.toInt()
        val dark = Color.rgb(
            ((accent shr 16) and 0xFF) * 6 / 10,
            ((accent shr 8) and 0xFF) * 6 / 10,
            (accent and 0xFF) * 6 / 10,
        )
        labelPaint.shader = RadialGradient(cx, cy, r * 0.36f, light, dark, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - dp(10f)
        if (r <= dp(20f)) return
        if (builtFor != r || builtAccent != accent || builtSize != width * 100000 + height) build(cx, cy, r)

        val d = deck
        val has = d != null && d.hasTrack
        val pos = if (has) d!!.positionMs else 0L
        val dur = if (has) d!!.durationMs else 0L
        val playing = has && d!!.isPlaying
        val angle = if (has) (pos % 1800L) / 1800f * 360f else 0f

        // glow, platter, progress ring
        if (playing || scratching) canvas.drawCircle(cx, cy, r + dp(10f), glowPaint)
        canvas.drawCircle(cx, cy, r, platterPaint)
        arcRect.set(cx - r + dp(3f), cy - r + dp(3f), cx + r - dp(3f), cy + r - dp(3f))
        canvas.drawArc(arcRect, -90f, 360f, false, trackPaint)
        if (dur > 0L) {
            progPaint.color = accent
            canvas.drawArc(arcRect, -90f, 360f * (pos.toFloat() / dur).coerceIn(0f, 1f), false, progPaint)
        }

        // strobe dots turn with the record
        val dotR = r * 0.925f
        dotPaint.color = if (playing) (accent and 0x00FFFFFF) or 0xAA000000.toInt() else Color.parseColor("#3A4256")
        for (i in 0 until 72) {
            val a = Math.toRadians((i * 5f + angle).toDouble())
            canvas.drawCircle(cx + (dotR * Math.cos(a)).toFloat(), cy + (dotR * Math.sin(a)).toFloat(), dp(1.1f), dotPaint)
        }

        // vinyl
        val rr = r * 0.86f
        canvas.drawCircle(cx, cy, rr, vinylPaint)
        val labelR = rr * 0.38f
        var g = rr - dp(3f)
        var n = 0
        while (g > labelR + dp(4f)) {
            groovePaint.color = if (n % 9 == 8) Color.parseColor("#2A3144") else Color.parseColor("#151A25")
            canvas.drawCircle(cx, cy, g, groovePaint)
            g -= dp(2.6f)
            n++
        }
        canvas.drawCircle(cx, cy, rr, sheenPaint)

        // label and marker
        canvas.save()
        canvas.rotate(angle, cx, cy)
        canvas.drawCircle(cx, cy, labelR, labelPaint)
        canvas.drawCircle(cx, cy, labelR * 0.78f, labelRingPaint)
        canvas.drawCircle(cx, cy, labelR, labelRingPaint)
        canvas.drawLine(cx, cy - labelR - dp(3f), cx, cy - rr + dp(5f), markPaint)
        textPaint.textSize = labelR * 0.95f
        canvas.drawText(label, cx, cy - labelR * 0.30f, textPaint)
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
                if (scratching) d.scratchHold()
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
