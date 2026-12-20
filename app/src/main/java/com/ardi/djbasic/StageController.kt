package com.ardi.djbasic

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import com.ardi.djbasic.databinding.ViewStageDeckBinding
import java.util.Locale

/** One deck of the full-screen themes (big waveforms / big discs). */
@SuppressLint("ClickableViewAccessibility")
class StageController(
    private val deck: Deck,
    private val other: () -> Deck,
    private val ui: ViewStageDeckBinding,
    private val accent: Int,
    letter: String,
    onLoad: () -> Unit,
    onSync: () -> Unit,
) {
    private var shownTitle = "\u0000"
    private var shownBpm = ""
    private var shownTime = ""
    private var shownPlaying: Boolean? = null

    init {
        ui.stWave.deck = deck
        ui.stWave.accent = accent
        ui.stPlatter.deck = deck
        ui.stPlatter.accent = accent
        ui.stPlatter.label = letter
        ui.stLoad.setOnClickListener { onLoad() }
        ui.stTitle.setOnClickListener { onLoad() }
        ui.stPlay.setOnClickListener { deck.playPressed(other()) }
        ui.stSync.setOnClickListener { onSync() }
        ui.stStart.setOnClickListener { deck.toStart() }
        ui.stCue.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    deck.cuePressed()
                    Ui.style(ui.stCue, true, accent)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    deck.cueReleased()
                    Ui.style(ui.stCue, false, accent)
                }
            }
            true
        }
    }

    /** theme: 1 = big waveforms, 2 = big discs. */
    fun setTheme(theme: Int) {
        val discs = theme == 2
        ui.stPlatter.visibility = if (discs) View.VISIBLE else View.GONE
        // the waveform theme gives every pixel to the waveform; tap the title to load a song
        ui.stButtons.visibility = if (discs) View.VISIBLE else View.GONE
        ui.stWave.windowMs = Prefs.zoomMs
        ui.stWave.boost = if (discs) 1f else 1.3f
        val pad = (ui.root.resources.displayMetrics.density * (if (discs) 6f else 3f)).toInt()
        ui.root.setPadding(pad, pad, pad, pad)
    }

    fun refresh() {
        ui.stWave.invalidate()
        if (ui.stPlatter.visibility == View.VISIBLE) {
            ui.stPlatter.invalidate()
            deck.scratchWarm()
        }

        if (deck.trackName != shownTitle) {
            shownTitle = deck.trackName
            ui.stTitle.text = if (deck.hasTrack) deck.trackName else "Press LOAD"
        }
        val bpm = when {
            deck.analyzing -> "..."
            deck.bpm <= 0f -> "--"
            else -> String.format(Locale.US, "%.1f", deck.effectiveBpm)
        }
        if (bpm != shownBpm) {
            shownBpm = bpm
            ui.stBpm.text = bpm
        }
        val pos = deck.positionMs / 1000L
        val dur = deck.durationMs / 1000L
        val t = String.format(Locale.US, "%d:%02d / %d:%02d", pos / 60, pos % 60, dur / 60, dur % 60)
        if (t != shownTime) {
            shownTime = t
            ui.stTime.text = t
        }
        val playing = deck.isPlaying
        if (playing != shownPlaying) {
            shownPlaying = playing
            Ui.style(ui.stPlay, playing, accent)
            ui.stPlay.text = if (playing) "PAUSE" else "PLAY"
        }
    }
}
