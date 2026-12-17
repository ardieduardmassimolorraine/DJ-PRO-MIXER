package com.ardi.djbasic

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.widget.Button
import android.widget.SeekBar
import com.ardi.djbasic.databinding.ViewDeckBinding
import java.util.Locale

/** Wires one deck's views to its [Deck]. The same setters are used by touch and by MIDI. */
@SuppressLint("ClickableViewAccessibility")
class DeckController(
    val deck: Deck,
    private val ui: ViewDeckBinding,
    private val accent: Int,
    private val onLoadRequested: () -> Unit,
) {
    private val ranges = floatArrayOf(8f, 16f, 50f)
    private var rangeIndex = 0
    private var tempoFader = 0.5f
    private var seeking = false
    private var shownPlaying: Boolean? = null
    private var shownTrack = "\u0000"
    private var keylockShown = false

    private val knobs get() = listOf(ui.knobLow, ui.knobMid, ui.knobHigh)

    init {
        knobs.forEachIndexed { band, knob ->
            knob.accent = accent
            knob.value = 0.5f
            knob.onChange = { v -> setEq(band, v, false) }
        }

        ui.tempo.accent = accent
        ui.tempo.detentCenter = true
        ui.tempo.value = 0.5f
        ui.tempo.onChange = { v -> setTempoFader(v, false) }

        ui.volume.accent = accent
        ui.volume.value = deck.channel
        ui.volume.onChange = { v -> setVolume(v, false) }

        ui.btnLoad.setOnClickListener { onLoadRequested() }
        ui.btnPlay.setOnClickListener { deck.togglePlay() }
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

        ui.btnRange.setOnClickListener {
            rangeIndex = (rangeIndex + 1) % ranges.size
            updateRangeLabel()
            setTempoFader(tempoFader, false)
        }
        ui.btnKeylock.setOnClickListener {
            deck.keylock = !deck.keylock
            refreshKeylock()
        }

        ui.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) ui.time.text = timeText(progress.toLong(), deck.durationMs)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                seeking = false
                deck.seekTo(seekBar.progress.toLong())
            }
        })

        updateRangeLabel()
        setTempoFader(0.5f, true)
        refreshKeylock()
    }

    /** fader: 1 = top. Top is slower (-), bottom is faster (+), like a real pitch fader. */
    fun setTempoFader(fader: Float, updateView: Boolean) {
        var v = fader.coerceIn(0f, 1f)
        if (kotlin.math.abs(v - 0.5f) < 0.01f) v = 0.5f
        tempoFader = v
        val percent = (0.5f - v) * 2f * ranges[rangeIndex]
        deck.setTempoPercent(percent)
        if (updateView) ui.tempo.value = v
        ui.tempoLabel.text = String.format(Locale.US, "%+.1f%%", percent)
    }

    fun setVolume(v: Float, updateView: Boolean) {
        deck.channel = v
        if (updateView) ui.volume.value = v
    }

    /** band: 0 = low, 1 = mid, 2 = high. */
    fun setEq(band: Int, v: Float, updateView: Boolean) {
        deck.setEq(band, v)
        if (updateView) knobs[band].value = v
    }

    fun refresh() {
        if (deck.trackName != shownTrack) {
            shownTrack = deck.trackName
            ui.title.text = if (deck.hasTrack) deck.trackName else "Tap LOAD to choose a track"
        }
        if (!seeking) {
            val dur = deck.durationMs
            val pos = deck.positionMs
            val max = dur.toInt().coerceAtLeast(1)
            if (ui.seek.max != max) ui.seek.max = max
            ui.seek.progress = pos.toInt().coerceIn(0, max)
            ui.time.text = timeText(pos, dur)
        }
        val playing = deck.isPlaying
        if (playing != shownPlaying) {
            shownPlaying = playing
            setActive(ui.btnPlay, playing)
            ui.btnPlay.text = if (playing) "PAUSE" else "PLAY"
        }
    }

    private fun updateRangeLabel() {
        ui.btnRange.text = "\u00B1" + ranges[rangeIndex].toInt() + "%"
    }

    private fun refreshKeylock() {
        keylockShown = deck.keylock
        setActive(ui.btnKeylock, keylockShown)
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

    private fun timeText(pos: Long, dur: Long): String {
        val remaining = (dur - pos).coerceAtLeast(0L)
        return fmt(pos) + "   -" + fmt(remaining)
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
