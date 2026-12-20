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
 * trim gain, 3-band EQ, DJ filter, three Beat FX slots, reverb, then the output stage that applies
 * channel volume and headphone cue / split routing. Knob values are 0..1 with 0.5 as the neutral
 * centre (reverb: 0 = dry). The output is always stereo.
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

    /** Output gain for the left / right ear. In [mono] mode the mono sum is scaled by these. */
    @Volatile
    var gainL = 0f

    @Volatile
    var gainR = 0f

    /** Split cue: send the mono sum, left = cue, right = master. */
    @Volatile
    var mono = false

    @Volatile
    var bank: FxBank? = null

    @Volatile
    var deckBit = 1

    /** Returns the deck's current BPM (tempo included), or 0 if unknown. */
    @Volatile
    var bpmSource: (() -> Float)? = null

    /** Pad FX: effect id held by a pad on this deck, or -1. Uses the extra fourth slot. */
    @Volatile
    var padFx = -1

    /** Vocal tricks: 0 off, 1 reduce vocals, 2 vocals only, 3 bass only. Not real stems. */
    @Volatile
    var stem = 0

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

    private var curL = 0f
    private var curR = 0f
    private var fadeLeft = 0

    private val total = FxBank.SLOTS + 1
    private val slots = arrayOfNulls<BeatEffect>(total)
    private val slotId = IntArray(total) { -1 }
    private val wasOn = BooleanArray(total)
    private val isOn = BooleanArray(total)
    private val tail = IntArray(total)

    private val stLow = Biquad()
    private val stHigh = Biquad()
    private val stVoiceHp = Biquad()
    private val stVoiceLp = Biquad()
    private var stemSet = -1

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun onFlush() {
        val newRate = inputAudioFormat.sampleRate.toDouble()
        if (newRate != rate) {
            for (i in slots.indices) {
                slots[i] = null
                slotId[i] = -1
                wasOn[i] = false
                tail[i] = 0
            }
        }
        rate = newRate
        channels = inputAudioFormat.channelCount
        lowF.reset()
        midF.reset()
        highF.reset()
        filt.reset()
        stLow.reset()
        stHigh.reset()
        stVoiceHp.reset()
        stVoiceLp.reset()
        stemSet = -1
        cLow = Float.NaN
        cMid = Float.NaN
        cHigh = Float.NaN
        cFilter = Float.NaN
        val r = reverbUnit
        if (r == null || r.rate != rate) reverbUnit = Reverb(rate) else r.clear()
        // short fade-in so seeks and loop jumps do not click
        fadeLeft = FADE_FRAMES
    }

    override fun onReset() {
        reverbUnit = null
        for (i in slots.indices) {
            slots[i] = null
            slotId[i] = -1
            wasOn[i] = false
            tail[i] = 0
        }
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

    /** Create / start / stop the Beat FX slots (and the pad FX slot) for this buffer. */
    private fun prepareSlots(bk: FxBank) {
        val bpm = bpmSource?.invoke() ?: 0f
        val beatMs = 60000.0 / (if (bpm > 40f) bpm.toDouble() else 120.0)
        val idx = bk.beatIndex.coerceIn(0, FxBank.BEAT_VALUES.size - 1)
        val period = beatMs * FxBank.BEAT_VALUES[idx]
        val assigned = (bk.assignMask and deckBit) != 0
        val mask = bk.onMask
        val pad = padFx
        for (s in 0 until total) {
            val pads = s == FxBank.SLOTS
            val want = if (pads) (if (pad >= 0) pad else slotId[s]) else bk.effect[s]
            if (want < 0) {
                isOn[s] = false
                continue
            }
            var e = slots[s]
            if (e == null || slotId[s] != want) {
                e = FxBank.create(want, rate)
                slots[s] = e
                slotId[s] = want
                wasOn[s] = false
                tail[s] = 0
            }
            val on = if (pads) pad >= 0 else (assigned && ((mask shr s) and 1) == 1)
            if (on && !wasOn[s]) {
                e.start()
                tail[s] = 0
            }
            if (!on && wasOn[s]) {
                e.stop()
                tail[s] = if (e.hasTail) (rate * 3.5).toInt() else 0
            }
            wasOn[s] = on
            isOn[s] = on
            if (pads) e.setParams(0.85f, beatMs * 0.5) else e.setParams(bk.level, period)
        }
    }

    private fun updateStem() {
        val m = stem
        if (m == stemSet) return
        stemSet = m
        stLow.lowpass(rate, 150.0, 0.707)
        stHigh.highpass(rate, 150.0, 0.707)
        stVoiceHp.highpass(rate, 220.0, 0.707)
        stVoiceLp.lowpass(rate, 4800.0, 0.707)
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
        val ch = channels
        val frameBytes = 2 * ch
        val frames = (limit - pos) / frameBytes
        if (frames <= 0) {
            inputBuffer.position(limit)
            return
        }
        val out = replaceOutputBuffer(frames * 4)
        updateCoefficients()
        updateStem()
        val stemMode = stem

        val gain = 10.0.pow(gainDb / 20.0).toFloat()
        val rv = reverb
        val reverbOn = rv > 0.01f
        val unit = reverbUnit
        val eqOn = eqActive
        val filterOn = filterActive
        val bk = bank
        if (bk != null) prepareSlots(bk) else java.util.Arrays.fill(isOn, false)

        val tgtL = gainL
        val tgtR = gainR
        val stepL = (tgtL - curL) / frames
        val stepR = (tgtR - curR) / frames
        var cl = curL
        var cr = curR
        val mon = mono
        var fade = fadeLeft
        var peak = 0f
        var p = pos

        for (i in 0 until frames) {
            var l = inputBuffer.getShort(p) / 32768f
            var r = if (ch == 2) inputBuffer.getShort(p + 2) / 32768f else l
            p += frameBytes
            l *= gain
            r *= gain
            if (stemMode != 0) {
                when (stemMode) {
                    1 -> {
                        // reduce what sits in the centre above the bass: vocals, snare top
                        val lo0 = stLow.process(l, 0)
                        val lo1 = stLow.process(r, 1)
                        val h0 = stHigh.process(l, 0)
                        val h1 = stHigh.process(r, 1)
                        val c = (h0 + h1) * 0.5f
                        l = lo0 + h0 - 0.85f * c
                        r = lo1 + h1 - 0.85f * c
                    }

                    2 -> {
                        // keep the centre band where voices live
                        val v = stVoiceLp.process(stVoiceHp.process((l + r) * 0.5f, 0), 0) * 1.6f
                        l = v
                        r = v
                    }

                    else -> {
                        l = stLow.process(l, 0)
                        r = stLow.process(r, 1)
                    }
                }
            }
            if (eqOn) {
                l = highF.process(midF.process(lowF.process(l, 0), 0), 0)
                r = highF.process(midF.process(lowF.process(r, 1), 1), 1)
            }
            if (filterOn) {
                l = filt.process(l, 0)
                r = filt.process(r, 1)
            }
            for (s in 0 until total) {
                val e = slots[s] ?: continue
                if (isOn[s]) {
                    e.inGain = 1f
                    e.tick(l, r)
                    l = e.outL
                    r = e.outR
                } else if (tail[s] > 0) {
                    tail[s] = tail[s] - 1
                    e.inGain = 0f
                    e.tick(l, r)
                    l = e.outL
                    r = e.outR
                } else if (e.needsHistory) {
                    e.idle(l, r)
                }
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

            if (fade > 0) {
                val f = 1f - fade.toFloat() / FADE_FRAMES
                l *= f
                r *= f
                fade--
            }
            cl += stepL
            cr += stepR
            val oL: Float
            val oR: Float
            if (mon) {
                val m = (l + r) * 0.5f
                oL = m * cl
                oR = m * cr
            } else {
                oL = l * cl
                oR = r * cr
            }
            out.putShort((oL * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            out.putShort((oR * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
        curL = tgtL
        curR = tgtR
        fadeLeft = fade
        inputBuffer.position(limit)
        out.flip()
        level = min(1f, peak)
    }

    companion object {
        private const val FADE_FRAMES = 384
    }
}
