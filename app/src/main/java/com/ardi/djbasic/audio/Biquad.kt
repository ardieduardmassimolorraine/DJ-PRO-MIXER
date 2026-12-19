package com.ardi.djbasic.audio

import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Two-channel biquad filter using the RBJ cookbook formulas. */
class Biquad {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private val z1 = FloatArray(2)
    private val z2 = FloatArray(2)

    fun reset() {
        z1.fill(0f)
        z2.fill(0f)
    }

    private fun set(nb0: Double, nb1: Double, nb2: Double, na0: Double, na1: Double, na2: Double) {
        b0 = (nb0 / na0).toFloat()
        b1 = (nb1 / na0).toFloat()
        b2 = (nb2 / na0).toFloat()
        a1 = (na1 / na0).toFloat()
        a2 = (na2 / na0).toFloat()
    }

    fun lowShelf(fs: Double, f: Double, gainDb: Double, q: Double = 0.707) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * f / fs
        val cw = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val sa = 2.0 * sqrt(a) * alpha
        set(
            a * ((a + 1) - (a - 1) * cw + sa),
            2 * a * ((a - 1) - (a + 1) * cw),
            a * ((a + 1) - (a - 1) * cw - sa),
            (a + 1) + (a - 1) * cw + sa,
            -2 * ((a - 1) + (a + 1) * cw),
            (a + 1) + (a - 1) * cw - sa,
        )
    }

    fun highShelf(fs: Double, f: Double, gainDb: Double, q: Double = 0.707) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * f / fs
        val cw = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val sa = 2.0 * sqrt(a) * alpha
        set(
            a * ((a + 1) + (a - 1) * cw + sa),
            -2 * a * ((a - 1) + (a + 1) * cw),
            a * ((a + 1) + (a - 1) * cw - sa),
            (a + 1) - (a - 1) * cw + sa,
            2 * ((a - 1) - (a + 1) * cw),
            (a + 1) - (a - 1) * cw - sa,
        )
    }

    fun peaking(fs: Double, f: Double, gainDb: Double, q: Double = 0.7) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * f / fs
        val cw = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        set(
            1 + alpha * a,
            -2 * cw,
            1 - alpha * a,
            1 + alpha / a,
            -2 * cw,
            1 - alpha / a,
        )
    }

    fun lowpass(fs: Double, f: Double, q: Double = 0.9) {
        val w0 = 2.0 * Math.PI * f / fs
        val cw = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        set((1 - cw) / 2, 1 - cw, (1 - cw) / 2, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun highpass(fs: Double, f: Double, q: Double = 0.9) {
        val w0 = 2.0 * Math.PI * f / fs
        val cw = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        set((1 + cw) / 2, -(1 + cw), (1 + cw) / 2, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun process(x: Float, ch: Int): Float {
        val y = b0 * x + z1[ch]
        z1[ch] = b1 * x - a1 * y + z2[ch]
        z2[ch] = b2 * x - a2 * y
        return y
    }
}
