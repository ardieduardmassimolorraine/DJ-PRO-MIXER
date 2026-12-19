package com.ardi.djbasic

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.Toast
import com.ardi.djbasic.databinding.ViewDeckBinding
import com.ardi.djbasic.databinding.ViewStripBinding
import com.ardi.djbasic.ui.WaveformView
import java.util.Locale
import kotlin.math.abs

/**
 * Wires one deck's panel and its mixer channel strip to a [Deck].
 * Touch, MIDI and SYNC all go through the same public setters.
 */
@SuppressLint("ClickableViewAccessibility")
class DeckController(
    val deck: Deck,
    private val other: () -> Deck,
    private val ui: ViewDeckBinding,
    private val strip: ViewStripBinding,
    private val sampler: Sampler,
    private val accent: Int,
    private val letter: String,
    private val onLoadRequested: () -> Unit,
) {
    private val ranges = floatArrayOf(8f, 16f, 50f)
    private var rangeIndex = 0
    private var tempoFader = 0.5f

    private val handler = Handler(Looper.getMainLooper())
    private val pads: List<Button> = listOf(ui.pad0, ui.pad1, ui.pad2, ui.pad3, ui.pad4, ui.pad5, ui.pad6, ui.pad7)
    private val modes: List<Button> = listOf(ui.modeCue, ui.modeLoop, ui.modeJump, ui.modeSample)
    private val loopBeats = doubleArrayOf(0.125, 0.25, 0.5, 1.0, 2.0, 4.0, 8.0, 16.0)
    private val loopNames = arrayOf("1/8", "1/4", "1/2", "1", "2", "4", "8", "16")
    private val jumpBeats = intArrayOf(-8, -4, -2, -1, 1, 2, 4, 8)
    private val jumpNames = arrayOf("-8", "-4", "-2", "-1", "+1", "+2", "+4", "+8")

    private var padMode = 0
    private var previewPad = -1
    private val padDeleted = BooleanArray(8)
    private val padHold = arrayOfNulls<Runnable>(8)

    // change-detection so refresh() does no work (and allocates nothing) when nothing changed
    private var shownTrack = "\u0000"
    private var shownSec = -1L
    private var shownBpmKey = Int.MIN_VALUE
    private var shownPlaying: Boolean? = null
    private var shownPadsKey = -1L
    private var shownLoopKey = -1
    private var shownKeylock: Boolean? = null
    private var vu = 0f

    init {
        // channel strip
        listOf(strip.knobTrim, strip.knobHigh, strip.knobMid, strip.knobLow, strip.knobFilter, strip.knobRev)
            .forEach {
                it.accent = accent
                it.value = 0.5f
            }
        strip.knobRev.detent = false
        strip.knobRev.value = 0f
        strip.knobTrim.onChange = { v -> setTrim(v, false) }
        strip.knobHigh.onChange = { v -> setEq(2, v, false) }
        strip.knobMid.onChange = { v -> setEq(1, v, false) }
        strip.knobLow.onChange = { v -> setEq(0, v, false) }
        strip.knobFilter.onChange = { v -> setFilter(v, false) }
        strip.knobRev.onChange = { v -> setReverb(v, false) }
        strip.fader.accent = accent
        strip.fader.value = deck.channel
        strip.fader.onChange = { v -> setVolume(v, false) }

        // tempo
        ui.tempo.accent = accent
        ui.tempo.detentCenter = true
        ui.tempo.value = 0.5f
        ui.tempo.onChange = { v -> setTempoFader(v, false, true) }
        ui.btnRange.setOnClickListener { cycleRange() }
        ui.btnKeylock.setOnClickListener { deck.keylock = !deck.keylock }

        // transport
        ui.btnLoad.setOnClickListener { onLoadRequested() }
        ui.btnPlay.setOnClickListener { deck.togglePlay() }
        ui.btnSync.setOnClickListener { syncPressed() }
        ui.btnCue.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    deck.cuePressed()
                    setActive(ui.btnCue, true)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    deck.cueReleased()
                    setActive(ui.btnCue, false)
                }
            }
            true
        }

        // loops
        ui.btnLoopIn.setOnClickListener { deck.loopIn() }
        ui.btnLoopOut.setOnClickListener { deck.loopOut() }
        ui.btnLoop.setOnClickListener { deck.toggleLoop() }
        ui.btnHalf.setOnClickListener { deck.halveLoop() }
        ui.btnDouble.setOnClickListener { deck.doubleLoop() }

        // pad modes and pads
        modes.forEachIndexed { i, b -> b.setOnClickListener { setPadMode(i) } }
        pads.forEachIndexed { i, b ->
            b.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> padEvent(i, true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> padEvent(i, false)
                }
                true
            }
        }

        ui.platter.deck = deck
        ui.platter.accent = accent
        ui.platter.label = letter

        updateRangeLabel()
        setTempoFader(0.5f, true, true)
    }

    fun setDiscs(on: Boolean) {
        ui.platter.visibility = if (on) View.VISIBLE else View.GONE
        ui.padRows.visibility = if (on) View.GONE else View.VISIBLE
    }

    private fun cycleRange() {
        rangeIndex = (rangeIndex + 1) % ranges.size
        updateRangeLabel()
        setTempoFader(tempoFader, false, true)
    }

    private fun setPadMode(i: Int) {
        padMode = i
        shownPadsKey = -1L
    }

    /** Make every control of this deck learnable by MIDI. [p] is the id prefix, [name] the label. */
    fun register(l: MidiLearn, p: String, name: String) {
        l.addButton("$p.play", "$name PLAY", ui.btnPlay) { if (it) deck.togglePlay() }
        l.addButton("$p.cue", "$name CUE", ui.btnCue) { if (it) deck.cuePressed() else deck.cueReleased() }
        l.addButton("$p.sync", "$name SYNC", ui.btnSync) { if (it) syncPressed() }
        l.addButton("$p.load", "$name LOAD", ui.btnLoad) { if (it) onLoadRequested() }
        l.addButton("$p.loopin", "$name LOOP IN", ui.btnLoopIn) { if (it) deck.loopIn() }
        l.addButton("$p.loopout", "$name LOOP OUT", ui.btnLoopOut) { if (it) deck.loopOut() }
        l.addButton("$p.loop", "$name LOOP", ui.btnLoop) { if (it) deck.toggleLoop() }
        l.addButton("$p.half", "$name LOOP 1/2", ui.btnHalf) { if (it) deck.halveLoop() }
        l.addButton("$p.double", "$name LOOP x2", ui.btnDouble) { if (it) deck.doubleLoop() }
        l.addButton("$p.key", "$name KEY LOCK", ui.btnKeylock) { if (it) deck.keylock = !deck.keylock }
        l.addButton("$p.range", "$name TEMPO RANGE", ui.btnRange) { if (it) cycleRange() }
        val modeNames = arrayOf("CUES", "LOOPS", "JUMP", "SAMPLER")
        modes.forEachIndexed { i, b ->
            l.addButton("$p.mode$i", "$name PADS: ${modeNames[i]}", b) { if (it) setPadMode(i) }
        }
        pads.forEachIndexed { i, b ->
            l.addButton("$p.pad$i", "$name PAD ${i + 1}", b) { down -> padEvent(i, down) }
        }
        l.addValue("$p.vol", "$name CHANNEL FADER", strip.fader) { setVolume(it, true) }
        l.addValue("$p.tempo", "$name TEMPO FADER", ui.tempo) { setTempoFader(1f - it, true, true) }
        l.addValue("$p.trim", "$name TRIM", strip.knobTrim) { setTrim(it, true) }
        l.addValue("$p.hi", "$name EQ HIGH", strip.knobHigh) { setEq(2, it, true) }
        l.addValue("$p.mid", "$name EQ MID", strip.knobMid) { setEq(1, it, true) }
        l.addValue("$p.low", "$name EQ LOW", strip.knobLow) { setEq(0, it, true) }
        l.addValue("$p.filter", "$name FILTER", strip.knobFilter) { setFilter(it, true) }
        l.addValue("$p.rev", "$name REVERB", strip.knobRev) { setReverb(it, true) }
    }

    // ---- public controls (touch, MIDI) ----------------------------------------------------

    /** fader: 1 = top. Top is slower (-), bottom is faster (+), like a real pitch fader. */
    fun setTempoFader(fader: Float, updateView: Boolean, snap: Boolean) {
        var v = fader.coerceIn(0f, 1f)
        if (snap && abs(v - 0.5f) < 0.01f) v = 0.5f
        tempoFader = v
        val percent = (0.5f - v) * 2f * ranges[rangeIndex]
        deck.setTempoPercent(percent)
        if (updateView) ui.tempo.value = v
        ui.tempoLabel.text = String.format(Locale.US, "%+.1f%%", percent)
    }

    fun setVolume(v: Float, updateView: Boolean) {
        deck.channel = v
        if (updateView) strip.fader.value = v
    }

    /** band: 0 = low, 1 = mid, 2 = high. */
    fun setEq(band: Int, v: Float, updateView: Boolean) {
        deck.setEq(band, v)
        if (updateView) {
            when (band) {
                0 -> strip.knobLow.value = v
                1 -> strip.knobMid.value = v
                2 -> strip.knobHigh.value = v
            }
        }
    }

    fun setTrim(v: Float, updateView: Boolean) {
        deck.fx.gainDb = (v - 0.5f) * 2f * 12f
        if (updateView) strip.knobTrim.value = v
    }

    fun setFilter(v: Float, updateView: Boolean) {
        deck.fx.filter = v
        if (updateView) strip.knobFilter.value = v
    }

    fun setReverb(v: Float, updateView: Boolean) {
        deck.fx.reverb = v
        if (updateView) strip.knobRev.value = v
    }

    fun syncPressed() {
        val o = other()
        val pct = deck.syncPercentFor(o)
        if (pct == null) {
            val msg = if (deck.analyzing || o.analyzing) "Still analyzing - try again in a moment" else "SYNC needs a BPM on both decks"
            Toast.makeText(ui.root.context, msg, Toast.LENGTH_SHORT).show()
            return
        }
        while (abs(pct) > ranges[rangeIndex] && rangeIndex < ranges.size - 1) rangeIndex++
        updateRangeLabel()
        val v = (0.5f - pct / (2f * ranges[rangeIndex])).coerceIn(0f, 1f)
        setTempoFader(v, true, false)
        deck.alignPhaseTo(o)
    }

    fun padEvent(i: Int, down: Boolean) {
        if (i !in 0..7) return
        when (padMode) {
            0 -> hotCuePad(i, down)
            1 -> if (down) loopPad(i)
            2 -> if (down) deck.seekBy((jumpBeats[i] * beatLen()).toLong())
            3 -> if (down) sampler.play(i)
        }
    }

    private fun beatLen(): Double = if (deck.beatMs > 0.0) deck.beatMs else 500.0

    private fun hotCuePad(i: Int, down: Boolean) {
        if (down) {
            padDeleted[i] = false
            if (deck.cues[i] < 0L) {
                deck.setCue(i)
            } else {
                val r = Runnable {
                    deck.clearCue(i)
                    padDeleted[i] = true
                }
                padHold[i] = r
                handler.postDelayed(r, 700L)
                deck.jumpCue(i)
                if (!deck.isPlaying) {
                    deck.play()
                    previewPad = i
                }
            }
        } else {
            padHold[i]?.let { handler.removeCallbacks(it) }
            padHold[i] = null
            if (previewPad == i) {
                previewPad = -1
                deck.pause()
                if (!padDeleted[i]) deck.jumpCue(i)
            }
        }
    }

    private fun loopPad(i: Int) {
        val beats = loopBeats[i]
        if (deck.loopActive && abs(deck.loopBeats() - beats) < 0.01) deck.exitLoop() else deck.autoLoop(beats)
    }

    // ---- per-frame refresh ----------------------------------------------------------------

    fun refresh(wave: WaveformView) {
        wave.invalidate()
        if (ui.platter.visibility == View.VISIBLE) ui.platter.invalidate()

        if (deck.trackName != shownTrack) {
            shownTrack = deck.trackName
            ui.title.text = if (deck.hasTrack) deck.trackName else "Press LOAD"
        }

        val pos = deck.positionMs
        val sec = pos / 1000L
        if (sec != shownSec) {
            shownSec = sec
            val dur = deck.durationMs
            ui.time.text = fmt(pos) + "   -" + fmt((dur - pos).coerceAtLeast(0L))
        }

        val bpmKey = if (deck.analyzing) -1 else (deck.effectiveBpm * 10f).toInt()
        if (bpmKey != shownBpmKey) {
            shownBpmKey = bpmKey
            ui.bpm.text = when {
                deck.analyzing -> "..."
                deck.bpm <= 0f -> "--"
                else -> String.format(Locale.US, "%.1f", deck.effectiveBpm)
            }
        }

        val playing = deck.isPlaying
        if (playing != shownPlaying) {
            shownPlaying = playing
            setActive(ui.btnPlay, playing)
            ui.btnPlay.text = if (playing) "PAUSE" else "PLAY"
        }
        if (deck.keylock != shownKeylock) {
            shownKeylock = deck.keylock
            setActive(ui.btnKeylock, deck.keylock)
        }

        val loopKey = (if (deck.loopActive) 1 else 0) + (if (deck.loopEndMs > deck.loopStartMs) 2 else 0) +
            (deck.loopBeats() * 100).toInt() * 4
        if (loopKey != shownLoopKey) {
            shownLoopKey = loopKey
            setActive(ui.btnLoop, deck.loopActive)
            ui.loopInfo.text = if (deck.loopActive) {
                val b = deck.loopBeats()
                if (b > 0.0) "LOOP " + formatBeats(b) else "LOOP"
            } else {
                ""
            }
        }

        var mask = 0L
        for (i in 0 until 8) if (deck.cues[i] >= 0L) mask = mask or (1L shl i)
        val loopPadKey = if (deck.loopActive) (deck.loopBeats() * 1000).toLong() else 0L
        val padsKey = padMode.toLong() + (mask shl 4) + (loopPadKey shl 12)
        if (padsKey != shownPadsKey) {
            shownPadsKey = padsKey
            relabelPads()
        }

        // level meter: fast attack, slow release
        val raw = if (playing) deck.fx.level * deck.channel else 0f
        vu = if (raw > vu) raw else vu * 0.88f
        strip.vu.level = vu
    }

    private fun relabelPads() {
        modes.forEachIndexed { i, b -> setActive(b, i == padMode) }
        for (i in 0 until 8) {
            val b = pads[i]
            when (padMode) {
                0 -> {
                    val set = deck.cues[i] >= 0L
                    b.text = (i + 1).toString()
                    paint(b, if (set) WaveformView.CUE_COLORS[i] else 0, if (set) Color.parseColor("#0B0D12") else Color.parseColor("#7C879C"))
                }

                1 -> {
                    b.text = loopNames[i]
                    val on = deck.loopActive && abs(deck.loopBeats() - loopBeats[i]) < 0.01
                    paint(b, if (on) Color.parseColor("#3CE08A") else 0, if (on) Color.parseColor("#0B0D12") else Color.parseColor("#EAF0FF"))
                }

                2 -> {
                    b.text = jumpNames[i]
                    paint(b, 0, Color.parseColor("#EAF0FF"))
                }

                else -> {
                    b.text = sampler.names[i]
                    paint(b, 0, Color.parseColor("#EAF0FF"))
                }
            }
        }
    }

    /** fill = 0 means the default pad background. */
    private fun paint(b: Button, fill: Int, textColor: Int) {
        if (fill == 0) {
            b.setBackgroundResource(R.drawable.btn_bg)
        } else {
            b.background = GradientDrawable().apply {
                cornerRadius = b.resources.displayMetrics.density * 10f
                setColor(fill)
            }
        }
        b.setTextColor(textColor)
    }

    private fun updateRangeLabel() {
        ui.btnRange.text = "+-" + ranges[rangeIndex].toInt() + "%"
    }

    private fun setActive(btn: Button, active: Boolean) {
        if (active) {
            btn.background = GradientDrawable().apply {
                cornerRadius = btn.resources.displayMetrics.density * 10f
                setColor(accent)
            }
            btn.setTextColor(Color.parseColor("#0B0D12"))
        } else {
            btn.setBackgroundResource(R.drawable.btn_bg)
            btn.setTextColor(Color.parseColor("#EAF0FF"))
        }
    }

    private fun formatBeats(b: Double): String = when {
        b >= 1.0 -> String.format(Locale.US, "%.0f", b)
        else -> "1/" + Math.round(1.0 / b)
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
