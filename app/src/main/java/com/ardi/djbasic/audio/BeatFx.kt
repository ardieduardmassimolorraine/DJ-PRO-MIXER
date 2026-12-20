package com.ardi.djbasic.audio

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.tan

private const val TWO_PI = 2.0 * PI

private fun readFrac(buf: FloatArray, wp: Int, delay: Double): Float {
    val size = buf.size
    var rp = wp - delay
    while (rp < 0.0) rp += size
    var i0 = rp.toInt()
    if (i0 >= size) i0 -= size
    val frac = (rp - i0).toFloat()
    val i1 = if (i0 + 1 >= size) 0 else i0 + 1
    return buf[i0] * (1f - frac) + buf[i1] * frac
}

/**
 * One beat effect. The processor calls [setParams] once per audio buffer, then [tick] for every
 * stereo frame while the effect is on. [tick] returns the full signal (dry + wet) in outL/outR.
 */
abstract class BeatEffect(protected val rate: Double) {
    @JvmField
    var outL = 0f

    @JvmField
    var outR = 0f

    /** 1 while the effect is on, 0 while only its tail rings out. */
    @JvmField
    var inGain = 1f

    protected var level = 0f
    protected var periodMs = 500.0

    /** True if the effect keeps sounding after it is switched off (echo, reverb). */
    open val hasTail: Boolean get() = false

    /** True if the effect wants to hear the signal even while it is off (beat roll). */
    open val needsHistory: Boolean get() = false

    open fun setParams(level: Float, periodMs: Double) {
        this.level = level
        this.periodMs = periodMs
    }

    abstract fun tick(l: Float, r: Float)

    open fun idle(l: Float, r: Float) {}
    open fun start() {}
    open fun stop() {}
}

/** Feedback delay locked to the beat. With [ping] the repeats bounce between the ears. */
class EchoFx(rate: Double, private val ping: Boolean) : BeatEffect(rate) {
    private val size = (rate * 2.2).toInt()
    private val bl = FloatArray(size)
    private val br = FloatArray(size)
    private var wp = 0
    private var delay = rate * 0.5

    override val hasTail: Boolean get() = true

    override fun tick(l: Float, r: Float) {
        val target = (periodMs * 0.001 * rate).coerceIn(rate * 0.03, rate * 2.0)
        delay += (target - delay) * 0.0004
        val dl = readFrac(bl, wp, delay)
        val dr = readFrac(br, wp, delay)
        val fb = 0.42f + 0.28f * level
        val gi = inGain
        if (ping) {
            bl[wp] = (l + r) * 0.5f * gi + dr * fb
            br[wp] = dl * fb
        } else {
            bl[wp] = l * gi + dl * fb
            br[wp] = r * gi + dr * fb
        }
        wp++
        if (wp >= size) wp = 0
        outL = l + dl * level
        outR = r + dr * level
    }
}

/** Sweeping short delay with feedback. */
class FlangerFx(rate: Double) : BeatEffect(rate) {
    private val size = (rate * 0.03).toInt() + 8
    private val bl = FloatArray(size)
    private val br = FloatArray(size)
    private var wp = 0
    private var phase = 0.0

    override fun tick(l: Float, r: Float) {
        val lfoSec = (periodMs * 4.0 * 0.001).coerceIn(2.0, 16.0)
        phase += 1.0 / (lfoSec * rate)
        if (phase >= 1.0) phase -= 1.0
        val s = 0.5 + 0.5 * sin(TWO_PI * phase)
        val wl = readFrac(bl, wp, rate * (0.0004 + 0.0055 * s))
        val wr = readFrac(br, wp, rate * (0.0004 + 0.0055 * (1.0 - s)))
        bl[wp] = l + wl * 0.55f
        br[wp] = r + wr * 0.55f
        wp++
        if (wp >= size) wp = 0
        val norm = 1f / (1f + 0.3f * level)
        outL = (l + wl * level) * norm
        outR = (r + wr * level) * norm
    }
}

/** Four all-pass stages swept by a slow LFO. */
class PhaserFx(rate: Double) : BeatEffect(rate) {
    private val zl = FloatArray(4)
    private val zr = FloatArray(4)
    private var phase = 0.0
    private var coef = 0f
    private var count = 0
    private var fbL = 0f
    private var fbR = 0f

    override fun tick(l: Float, r: Float) {
        if (count <= 0) {
            count = 32
            val lfoSec = (periodMs * 8.0 * 0.001).coerceIn(2.0, 20.0)
            phase += 32.0 / (lfoSec * rate)
            if (phase >= 1.0) phase -= 1.0
            val s = 0.5 + 0.5 * sin(TWO_PI * phase)
            val f = 250.0 * 12.0.pow(s)
            val t = tan(PI * f / rate)
            coef = ((t - 1.0) / (t + 1.0)).toFloat()
        }
        count--
        var xl = l + fbL * 0.45f
        var xr = r + fbR * 0.45f
        for (i in 0 until 4) {
            val yl = coef * xl + zl[i]
            zl[i] = xl - coef * yl
            xl = yl
            val yr = coef * xr + zr[i]
            zr[i] = xr - coef * yr
            xr = yr
        }
        fbL = xl
        fbR = xr
        val norm = 1f / (1f + 0.35f * level)
        outL = (l + xl * level) * norm
        outR = (r + xr * level) * norm
    }
}

/** Rhythmic gate ("trans"): chops the sound on the beat. Depth sets how far it closes. */
class GateFx(rate: Double) : BeatEffect(rate) {
    private var phase = 0.0
    private var gain = 1f

    override fun start() {
        phase = 0.0
    }

    override fun tick(l: Float, r: Float) {
        phase += 1.0 / (periodMs * 0.001 * rate)
        if (phase >= 1.0) phase -= 1.0
        val target = if (phase < 0.5) 1f else 1f - level
        gain += (target - gain) * 0.004f
        outL = l * gain
        outR = r * gain
    }
}

/** Beat repeat: grabs the last beat-fraction and loops it while on. Depth blends it in. */
class RollFx(rate: Double) : BeatEffect(rate) {
    private val size = (rate * 3.0).toInt()
    private val bl = FloatArray(size)
    private val br = FloatArray(size)
    private var wp = 0
    private var rolling = false
    private var capStart = 0
    private var capLen = 1
    private var pos = 0

    override val needsHistory: Boolean get() = true

    private fun record(l: Float, r: Float) {
        bl[wp] = l
        br[wp] = r
        wp++
        if (wp >= size) wp = 0
    }

    override fun idle(l: Float, r: Float) {
        record(l, r)
    }

    override fun start() {
        capLen = (periodMs * 0.001 * rate).toInt().coerceIn(64, size - 2)
        capStart = wp - capLen
        if (capStart < 0) capStart += size
        pos = 0
        rolling = true
    }

    override fun stop() {
        rolling = false
    }

    override fun tick(l: Float, r: Float) {
        if (!rolling) {
            record(l, r)
            outL = l
            outR = r
            return
        }
        var idx = capStart + pos
        if (idx >= size) idx -= size
        val rl = bl[idx]
        val rr = br[idx]
        pos++
        if (pos >= capLen) pos = 0
        outL = l * (1f - level) + rl * level
        outR = r * (1f - level) + rr * level
    }
}

/** Bit and sample-rate reducer. */
class CrushFx(rate: Double) : BeatEffect(rate) {
    private var holdL = 0f
    private var holdR = 0f
    private var count = 0
    private var factor = 1
    private var levels = 32768f
    private var mix = 0f

    override fun setParams(level: Float, periodMs: Double) {
        super.setParams(level, periodMs)
        factor = 1 + (level * 18f).toInt()
        levels = 2.0.pow(13.0 - 10.0 * level).toFloat()
        mix = minOf(1f, level * 6f)
    }

    override fun tick(l: Float, r: Float) {
        if (count <= 0) {
            count = factor
            holdL = l
            holdR = r
        }
        count--
        val cl = round(holdL * levels) / levels
        val cr = round(holdR * levels) / levels
        outL = l * (1f - mix) + cl * mix
        outR = r * (1f - mix) + cr * mix
    }
}

/** Big, long reverb for breakdowns. */
class SpaceFx(rate: Double) : BeatEffect(rate) {
    private val reverb = Reverb(rate, 0.93f, 0.25f)

    override val hasTail: Boolean get() = true

    override fun tick(l: Float, r: Float) {
        val g = inGain
        reverb.process(l * g, r * g)
        val dry = 1f - 0.2f * level
        outL = l * dry + reverb.wetL * level * 2.6f
        outR = r * dry + reverb.wetR * level * 2.6f
    }
}

/** High-passed noise riser that sweeps with the beat. */
class NoiseFx(rate: Double) : BeatEffect(rate) {
    private var seed = 22222
    private var lp = 0f
    private var phase = 0.0
    private var coef = 0.1f
    private var sweep = 0f
    private var count = 0

    override fun tick(l: Float, r: Float) {
        if (count <= 0) {
            count = 32
            val lfoSec = (periodMs * 8.0 * 0.001).coerceIn(2.0, 16.0)
            phase += 32.0 / (lfoSec * rate)
            if (phase >= 1.0) phase -= 1.0
            val s = 0.5 + 0.5 * sin(TWO_PI * phase)
            sweep = s.toFloat()
            val f = 400.0 * 10.0.pow(1.6 * s)
            coef = (1.0 - exp(-TWO_PI * f / rate)).toFloat()
        }
        count--
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 17)
        seed = seed xor (seed shl 5)
        val n = seed / 2147483648f
        lp += coef * (n - lp)
        val hp = n - lp
        val amp = level * 0.35f * (0.3f + 0.7f * sweep)
        outL = l + hp * amp
        outR = r + hp * amp
    }
}

/** Room reverb as a Beat FX. */
class ReverbFx(rate: Double) : BeatEffect(rate) {
    private val reverb = Reverb(rate, 0.86f, 0.2f)

    override val hasTail: Boolean get() = true

    override fun tick(l: Float, r: Float) {
        val g = inGain
        reverb.process(l * g, r * g)
        outL = l * (1f - 0.25f * level) + reverb.wetL * level * 1.9f
        outR = r * (1f - 0.25f * level) + reverb.wetR * level * 1.9f
    }
}

/** Warm tape-style echo: dark, slightly saturated repeats with a little wow. */
class TapeFx(rate: Double) : BeatEffect(rate) {
    private val size = (rate * 2.2).toInt()
    private val bl = FloatArray(size)
    private val br = FloatArray(size)
    private var wp = 0
    private var delay = rate * 0.5
    private var lpL = 0f
    private var lpR = 0f
    private var wow = 0.0

    override val hasTail: Boolean get() = true

    override fun tick(l: Float, r: Float) {
        val target = (periodMs * 0.001 * rate).coerceIn(rate * 0.04, rate * 2.0)
        delay += (target - delay) * 0.0004
        wow += 0.7 / rate
        if (wow >= 1.0) wow -= 1.0
        val d = delay * (1.0 + 0.003 * sin(TWO_PI * wow))
        val dl = readFrac(bl, wp, d)
        val dr = readFrac(br, wp, d)
        lpL += 0.35f * (dl - lpL)
        lpR += 0.35f * (dr - lpR)
        val fb = 0.5f + 0.25f * level
        val gi = inGain
        bl[wp] = kotlin.math.tanh((l * gi + lpL * fb).toDouble()).toFloat()
        br[wp] = kotlin.math.tanh((r * gi + lpR * fb).toDouble()).toFloat()
        wp++
        if (wp >= size) wp = 0
        outL = l + lpL * level * 1.1f
        outR = r + lpR * level * 1.1f
    }
}

/** Auto-pan: swings the sound between the ears on the beat. */
class PanFx(rate: Double) : BeatEffect(rate) {
    private var phase = 0.0

    override fun tick(l: Float, r: Float) {
        phase += 1.0 / (periodMs * 2.0 * 0.001 * rate)
        if (phase >= 1.0) phase -= 1.0
        val p = (0.5 + 0.5 * sin(TWO_PI * phase)).toFloat()
        outL = l * (1f - level * p)
        outR = r * (1f - level * (1f - p))
    }
}

/** Filter sweep locked to the beat: low-pass "wobble", or a high-pass sweep when [highPass]. */
class WobbleFx(rate: Double, private val highPass: Boolean) : BeatEffect(rate) {
    private var phase = 0.0
    private var lpL = 0f
    private var lpR = 0f
    private var coef = 0.1f
    private var count = 0

    override fun tick(l: Float, r: Float) {
        if (count <= 0) {
            count = 16
            phase += 16.0 / (periodMs * (if (highPass) 4.0 else 1.0) * 0.001 * rate)
            if (phase >= 1.0) phase -= 1.0
            val s = 0.5 + 0.5 * sin(TWO_PI * phase)
            val f = if (highPass) 150.0 * 10.0.pow(1.5 * s) else 180.0 * 10.0.pow(1.5 * s)
            coef = (1.0 - exp(-TWO_PI * f / rate)).toFloat()
        }
        count--
        lpL += coef * (l - lpL)
        lpR += coef * (r - lpR)
        val wl = if (highPass) l - lpL else lpL
        val wr = if (highPass) r - lpR else lpR
        outL = l * (1f - level) + wl * level
        outR = r * (1f - level) + wr * level
    }
}

/** Ring modulator: metallic robot voice. */
class RobotFx(rate: Double) : BeatEffect(rate) {
    private var phase = 0.0

    override fun tick(l: Float, r: Float) {
        phase += 110.0 / rate
        if (phase >= 1.0) phase -= 1.0
        val m = sin(TWO_PI * phase).toFloat()
        outL = l * (1f - level) + l * m * level * 1.4f
        outR = r * (1f - level) + r * m * level * 1.4f
    }
}
