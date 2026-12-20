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
import com.ardi.djbasic.audio.TrackInfo
import kotlin.math.ceil

/**
 * Scrolling waveform (top) with beat grid, cues and loop, plus a full-track overview strip (bottom).
 * Drag the waveform to scrub; tap the strip to jump.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var deck: Deck? = null
    var accent: Int = Color.CYAN

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    var windowMs = 7000f

    /** Makes the waveform taller than the normal 95% (clipped at the edges). */
    var boost = 1f
    private val bg = Paint().apply { color = Color.parseColor("#10131B") }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
    private val bass = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
    private val grid = Paint().apply { strokeWidth = 1f }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val head = Paint().apply {
        color = Color.WHITE
        strokeWidth = dp(1.5f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7C879C")
        textAlign = Paint.Align.CENTER
        textSize = dp(11f)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(8f)
        isFakeBoldText = true
    }

    private var waveBuf = FloatArray(0)
    private var bassBuf = FloatArray(0)
    private var overview: ByteArray? = null
    private var overviewFor: TrackInfo? = null
    private var overviewW = 0

    private var overviewTouch = false
    private var dragX = 0f
    private var dragPos = 0L
    private var lastSeek = 0L

    private fun zoomHeight() = height - dp(if (boost > 1f) 18f else 10f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bg)

        val d = deck
        if (d == null || !d.hasTrack) {
            canvas.drawText("No track loaded", w / 2f, h / 2f + dp(4f), text)
            return
        }
        val info = d.info
        if (info == null) {
            canvas.drawText(if (d.analyzing) "Analyzing track..." else "No waveform", w / 2f, h / 2f + dp(4f), text)
            return
        }

        val zh = zoomHeight()
        val cy = zh / 2f
        val pos = d.positionMs.toFloat()
        val start = pos - windowMs / 2f
        val pxPerMs = w / windowMs

        // waveform columns
        val cols = (w / 2f).toInt() + 1
        if (waveBuf.size < cols * 4) {
            waveBuf = FloatArray(cols * 4)
            bassBuf = FloatArray(cols * 4)
        }
        var nw = 0
        var nb = 0
        val peaks = info.peaks
        val lows = info.lows
        var x = 0f
        while (x < w) {
            val t = start + x / pxPerMs
            val idx = (t / 10f).toInt()
            if (t >= 0f && idx < peaks.size) {
                val a = minOf(cy, (peaks[idx].toInt() and 0xFF) / 255f * cy * 0.95f * boost)
                val b = minOf(a, (lows[idx].toInt() and 0xFF) / 255f * cy * 0.95f * boost)
                waveBuf[nw++] = x
                waveBuf[nw++] = cy - a
                waveBuf[nw++] = x
                waveBuf[nw++] = cy + a
                bassBuf[nb++] = x
                bassBuf[nb++] = cy - b
                bassBuf[nb++] = x
                bassBuf[nb++] = cy + b
            }
            x += 2f
        }
        wave.color = (accent and 0x00FFFFFF) or 0x99000000.toInt()
        bass.color = accent
        canvas.drawLines(waveBuf, 0, nw, wave)
        canvas.drawLines(bassBuf, 0, nb, bass)

        // beat grid
        val bm = d.beatMs
        if (bm > 0.0) {
            var k = ceil((start - info.firstBeatMs) / bm).toLong()
            var bt = info.firstBeatMs + k * bm
            while (bt < start + windowMs) {
                val bx = ((bt - start) * pxPerMs).toFloat()
                val bar = Math.floorMod(k, 4L) == 0L
                grid.color = if (bar) Color.parseColor("#B0FFFFFF".trim()) else Color.parseColor("#40FFFFFF")
                canvas.drawLine(bx, 0f, bx, zh, grid)
                k++
                bt = info.firstBeatMs + k * bm
            }
        }

        // loop region
        if (d.loopEndMs > d.loopStartMs && d.loopStartMs >= 0L) {
            val lx1 = (d.loopStartMs - start) * pxPerMs
            val lx2 = (d.loopEndMs - start) * pxPerMs
            mark.color = if (d.loopActive) Color.parseColor("#4D3CE08A") else Color.parseColor("#33FFFFFF")
            canvas.drawRect(lx1, 0f, lx2, zh, mark)
        }

        // hot cues
        for (i in 0 until 8) {
            val c = d.cues[i]
            if (c < 0L) continue
            val cx = (c - start) * pxPerMs
            if (cx < 0f || cx > w) continue
            mark.color = CUE_COLORS[i]
            canvas.drawRect(cx - 1f, 0f, cx + 1f, zh, mark)
            canvas.drawRect(cx, 0f, cx + dp(10f), dp(10f), mark)
            canvas.drawText((i + 1).toString(), cx + dp(2f), dp(8f), small)
        }

        // playhead
        canvas.drawLine(w / 2f, 0f, w / 2f, zh, head)

        drawOverview(canvas, d, info, w, h, zh)
    }

    private fun drawOverview(canvas: Canvas, d: Deck, info: TrackInfo, w: Float, h: Float, zh: Float) {
        val wi = w.toInt()
        if (wi <= 0) return
        if (overviewFor !== info || overviewW != wi || overview == null) {
            val n = info.peaks.size
            val arr = ByteArray(wi)
            for (px in 0 until wi) {
                val from = (px.toLong() * n / wi).toInt()
                val to = maxOf(from + 1, ((px + 1).toLong() * n / wi).toInt())
                var m = 0
                var i = from
                while (i < to && i < n) {
                    val v = info.peaks[i].toInt() and 0xFF
                    if (v > m) m = v
                    i++
                }
                arr[px] = m.toByte()
            }
            overview = arr
            overviewFor = info
            overviewW = wi
        }
        val ov = overview ?: return
        val top = zh + dp(2f)
        val oh = h - top
        wave.color = (accent and 0x00FFFFFF) or 0x80000000.toInt()
        for (px in 0 until wi) {
            val a = (ov[px].toInt() and 0xFF) / 255f * oh
            canvas.drawLine(px.toFloat(), h - a, px.toFloat(), h, wave)
        }
        val dur = d.durationMs.toFloat()
        if (dur > 0f) {
            val px = d.positionMs / dur * w
            canvas.drawRect(px - 1f, top, px + 1f, h, head)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val d = deck ?: return false
        if (!d.hasTrack) return false
        val zh = zoomHeight()
        val pxPerMs = width / windowMs
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                overviewTouch = e.y > zh
                if (overviewTouch) {
                    seekFraction(d, e.x)
                } else {
                    dragX = e.x
                    dragPos = d.positionMs
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (overviewTouch) {
                    seekFraction(d, e.x)
                } else {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastSeek > 30L) {
                        lastSeek = now
                        d.seekTo(dragPos - ((e.x - dragX) / pxPerMs).toLong())
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!overviewTouch) d.seekTo(dragPos - ((e.x - dragX) / pxPerMs).toLong())
            }
        }
        return true
    }

    private fun seekFraction(d: Deck, x: Float) {
        val dur = d.durationMs
        if (dur > 0L && width > 0) d.seekTo((x / width * dur).toLong())
    }

    companion object {
        val CUE_COLORS = intArrayOf(
            Color.parseColor("#FF5252"),
            Color.parseColor("#FFB84D"),
            Color.parseColor("#FFE94D"),
            Color.parseColor("#6BFF6B"),
            Color.parseColor("#4DFFD2"),
            Color.parseColor("#4D9DFF"),
            Color.parseColor("#B04DFF"),
            Color.parseColor("#FF4DC8"),
        )
    }
}
