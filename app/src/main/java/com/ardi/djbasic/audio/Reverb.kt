package com.ardi.djbasic.audio

internal class Comb(size: Int) {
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

internal class Allpass(size: Int) {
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

/** Freeverb-style stereo reverb. A higher [feedback] gives a longer tail. */
internal class Reverb(val rate: Double, private val feedback: Float = 0.84f, private val damp: Float = 0.2f) {
    private val scale = rate / 44100.0
    private val combL = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        .map { Comb((it * scale).toInt().coerceAtLeast(8)) }
    private val combR = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        .map { Comb(((it + 23) * scale).toInt().coerceAtLeast(8)) }
    private val apL = intArrayOf(556, 441, 341, 225).map { Allpass((it * scale).toInt().coerceAtLeast(8)) }
    private val apR = intArrayOf(556, 441, 341, 225).map { Allpass(((it + 23) * scale).toInt().coerceAtLeast(8)) }

    // keep the loudness about the same whatever the tail length
    private val inScale = 0.015f * (1f - feedback) / 0.16f

    var wetL = 0f
    var wetR = 0f

    fun process(l: Float, r: Float) {
        val input = (l + r) * inScale
        var oL = 0f
        var oR = 0f
        for (c in combL) oL += c.process(input, feedback, damp)
        for (c in combR) oR += c.process(input, feedback, damp)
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
