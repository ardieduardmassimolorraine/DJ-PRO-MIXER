package com.ardi.djbasic.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Per-deck DSP that runs inside ExoPlayer's audio pipeline:
 * trim gain, 3-band EQ, DJ filter (low-pass left of centre, high-pass right) and reverb.
 * All knob values are 0..1 with 0.5 as the neutral centre (reverb: 0 = dry).
 */
class DjFxProcessor : BaseAudioProcessor() {

    @Volatile
    var gainDb = 0f

    @Volatile
    var low = 0.5f

    @Volatile
    var mid = 0.5f

    @Volatile
    var high = 0.5f

    @Volatile
    var filter = 0.5f

    @Volatile
    var reverb = 0f

    /** Peak of the last processed buffer, 0..1. */
    @Volatile
    var level = 0f
        private set

    private var rate = 44100.0
    private var channels = 2
    private val lowF = Biquad()
    private val midF = Biquad()
    private val highF = Biquad()
    private val filt = Biquad()
    private var reverbUnit: Reverb? = null

    private var cLow = Float.NaN
    private var cMid = Float.NaN
    private var cHigh = Float.NaN
    private var cFilter = Float.NaN
    private var eqActive = false
    private var filterActive = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        rate = inputAudioFormat.sampleRate.toDouble()
        channels = inputAudioFormat.channelCount
        lowF.reset()
        midF.reset()
        highF.reset()
        filt.reset()
        cLow = Float.NaN
        cMid = Float.NaN
        cHigh = Float.NaN
        cFilter = Float.NaN
        val r = reverbUnit
        if (r == null || r.rate != rate) reverbUnit = Reverb(rate) else r.clear()
    }

    override fun onReset() {
        reverbUnit = null
    }

    private fun eqDb(v: Float): Float = when {
        abs(v - 0.5f) < 0.02f -> 0f
        v < 0.03f -> -60f
        v < 0.5f -> -26f * (0.5f - v) * 2f
        else -> 6f * (v - 0.5f) * 2f
    }

    private fun updateCoefficients() {
        val l = low
        val m = mid
        val h = high
        if (l != cLow || m != cMid || h != cHigh) {
            cLow = l
            cMid = m
            cHigh = h
            val dl = eqDb(l)
            val dm = eqDb(m)
            val dh = eqDb(h)
            lowF.lowShelf(rate, 200.0, dl.toDouble())
            midF.peaking(rate, 1000.0, dm.toDouble(), 0.5)
            highF.highShelf(rate, 4500.0, dh.toDouble())
            eqActive = dl != 0f || dm != 0f || dh != 0f
        }
        val f = filter
        if (f != cFilter) {
            cFilter = f
            if (abs(f - 0.5f) < 0.03f) {
                filterActive = false
            } else {
                val maxHz = rate * 0.45
                if (f < 0.5f) {
                    val t = ((0.5f - f) / 0.5f).toDouble()
                    filt.lowpass(rate, min(maxHz, 20000.0 * 10.0.pow(-2.3 * t)), 1.1)
                } else {
                    val t = ((f - 0.5f) / 0.5f).toDouble()
                    filt.highpass(rate, min(maxHz, 30.0 * 10.0.pow(2.6 * t)), 1.1)
                }
                filterActive = true
            }
        }
    }

    private fun softClip(x: Float): Float {
        val a = abs(x)
        if (a <= 0.95f) return x
        val y = 0.95f + 0.05f * tanh((a - 0.95f) / 0.05f)
        return if (x < 0f) -y else y
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val size = limit - pos
        if (size <= 0) return
        val out = replaceOutputBuffer(size)
        updateCoefficients()

        val ch = channels
        val gain = 10.0.pow(gainDb / 20.0).toFloat()
        val rv = reverb
        val reverbOn = rv > 0.01f
        val unit = reverbUnit
        val eqOn = eqActive
        val filterOn = filterActive
        var peak = 0f
        var p = pos

        while (p + 2 * ch <= limit) {
            var l = inputBuffer.getShort(p) / 32768f
            var r = if (ch == 2) inputBuffer.getShort(p + 2) / 32768f else l
            l *= gain
            r *= gain
            if (eqOn) {
                l = highF.process(midF.process(lowF.process(l, 0), 0), 0)
                r = highF.process(midF.process(lowF.process(r, 1), 1), 1)
            }
            if (filterOn) {
                l = filt.process(l, 0)
                r = filt.process(r, 1)
            }
            if (reverbOn && unit != null) {
                unit.process(l, r)
                l = l * (1f - 0.25f * rv) + unit.wetL * rv * 1.8f
                r = r * (1f - 0.25f * rv) + unit.wetR * rv * 1.8f
            }
            l = softClip(l)
            r = softClip(r)
            val al = abs(l)
            val ar = abs(r)
            if (al > peak) peak = al
            if (ar > peak) peak = ar
            out.putShort((l * 32767f).toInt().toShort())
            if (ch == 2) out.putShort((r * 32767f).toInt().toShort())
            p += 2 * ch
        }
        inputBuffer.position(limit)
        out.flip()
        level = min(1f, peak)
    }

    private class Comb(size: Int) {
        private val buf = FloatArray(size)
        private var idx = 0
        private var store = 0f

        fun process(input: Float, feedback: Float, damp: Float): Float {
            val o = buf[idx]
            store = o * (1f - damp) + store * damp
            buf[idx] = input + store * feedback
            idx++
            if (idx >= buf.size) idx = 0
            return o
        }

        fun clear() {
            buf.fill(0f)
            store = 0f
            idx = 0
        }
    }

    private class Allpass(size: Int) {
        private val buf = FloatArray(size)
        private var idx = 0

        fun process(input: Float): Float {
            val b = buf[idx]
            val o = -input + b
            buf[idx] = input + b * 0.5f
            idx++
            if (idx >= buf.size) idx = 0
            return o
        }

        fun clear() {
            buf.fill(0f)
            idx = 0
        }
    }

    /** Freeverb-style stereo reverb. */
    private class Reverb(val rate: Double) {
        private val scale = rate / 44100.0
        private val combL = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
            .map { Comb((it * scale).toInt().coerceAtLeast(8)) }
        private val combR = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
            .map { Comb(((it + 23) * scale).toInt().coerceAtLeast(8)) }
        private val apL = intArrayOf(556, 441, 341, 225).map { Allpass((it * scale).toInt().coerceAtLeast(8)) }
        private val apR = intArrayOf(556, 441, 341, 225).map { Allpass(((it + 23) * scale).toInt().coerceAtLeast(8)) }

        var wetL = 0f
        var wetR = 0f

        fun process(l: Float, r: Float) {
            val input = (l + r) * 0.015f
            var oL = 0f
            var oR = 0f
            for (c in combL) oL += c.process(input, 0.84f, 0.2f)
            for (c in combR) oR += c.process(input, 0.84f, 0.2f)
            for (a in apL) oL = a.process(oL)
            for (a in apR) oR = a.process(oR)
            wetL = oL
            wetR = oR
        }

        fun clear() {
            combL.forEach { it.clear() }
            combR.forEach { it.clear() }
            apL.forEach { it.clear() }
            apR.forEach { it.clear() }
            wetL = 0f
            wetR = 0f
        }
    }
}
