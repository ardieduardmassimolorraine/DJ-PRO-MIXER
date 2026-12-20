package com.ardi.djbasic

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import com.ardi.djbasic.audio.FxBank
import com.ardi.djbasic.databinding.ViewBottomBinding

/** Lit / unlit button look shared by the FX and headphone sections. */
object Ui {
    fun style(btn: Button, on: Boolean, color: Int) {
        if (on) {
            btn.background = GradientDrawable().apply {
                cornerRadius = btn.resources.displayMetrics.density * 9f
                setColor(color)
            }
            btn.setTextColor(Color.parseColor("#0A0C11"))
        } else {
            btn.setBackgroundResource(R.drawable.btn_bg)
            btn.setTextColor(Color.parseColor("#EAF0FF"))
        }
    }
}

/** Wires the bottom bar: Beat FX unit and headphone cue section. */
class FxController(
    private val ui: ViewBottomBinding,
    private val bank: FxBank,
    private val monitor: Monitor,
    private val decks: List<Deck>,
    private val sampler: Sampler,
) {
    private val fxColor = ui.root.context.getColor(R.color.fx)
    private val hpColor = ui.root.context.getColor(R.color.hp)
    private val sel: List<Button> = listOf(ui.fxSel0, ui.fxSel1, ui.fxSel2)
    private val on: List<Button> = listOf(ui.fxOn0, ui.fxOn1, ui.fxOn2)

    init {
        ui.fxLevel.accent = fxColor
        ui.fxLevel.detent = false
        ui.fxLevel.value = bank.level
        ui.fxLevel.onChange = { v -> setLevel(v, false) }

        for (s in 0 until FxBank.SLOTS) {
            on[s].setOnClickListener { toggle(s) }
            sel[s].setOnClickListener { choose(s) }
            sel[s].setOnLongClickListener {
                cycle(s, 1)
                true
            }
        }
        ui.fxBeatDown.setOnClickListener { beat(-1) }
        ui.fxBeatUp.setOnClickListener { beat(1) }
        ui.fxAssignA.setOnClickListener { toggleAssign(0) }
        ui.fxAssignB.setOnClickListener { toggleAssign(1) }

        ui.hpMix.accent = hpColor
        ui.hpMix.value = monitor.hpMix
        ui.hpMix.onChange = { v -> setHpMix(v, false) }
        ui.hpVol.accent = hpColor
        ui.hpVol.detent = false
        ui.hpVol.value = monitor.hpVol
        ui.hpVol.onChange = { v -> setHpVol(v, false) }
        ui.hpCueA.setOnClickListener { toggleCue(0) }
        ui.hpCueB.setOnClickListener { toggleCue(1) }
        ui.hpSplit.setOnClickListener { toggleSplit() }

        render()
        applyMonitor()
    }

    // ---- Beat FX ------------------------------------------------------------------------------

    fun toggle(slot: Int) {
        bank.onMask = bank.onMask xor (1 shl slot)
        render()
    }

    fun cycle(slot: Int, dir: Int) {
        val n = FxBank.NAMES.size
        bank.effect[slot] = ((bank.effect[slot] + dir) % n + n) % n
        render()
    }

    private fun choose(slot: Int) {
        AlertDialog.Builder(ui.root.context)
            .setTitle("Effect for FX ${slot + 1}")
            .setItems(FxBank.NAMES) { _, which ->
                bank.effect[slot] = which
                render()
            }
            .show()
    }

    fun beat(dir: Int) {
        bank.beatIndex = (bank.beatIndex + dir).coerceIn(0, FxBank.BEAT_VALUES.size - 1)
        render()
    }

    fun toggleAssign(bit: Int) {
        bank.assignMask = bank.assignMask xor (1 shl bit)
        render()
    }

    fun setLevel(v: Float, updateView: Boolean) {
        bank.level = v
        if (updateView) ui.fxLevel.value = v
    }

    // ---- headphones ---------------------------------------------------------------------------

    fun toggleCue(i: Int) {
        monitor.cue[i] = !monitor.cue[i]
        applyMonitor()
        render()
    }

    fun toggleSplit() {
        monitor.split = !monitor.split
        applyMonitor()
        render()
    }

    fun setHpMix(v: Float, updateView: Boolean) {
        monitor.hpMix = v
        Prefs.hpMix = v
        if (updateView) ui.hpMix.value = v
        applyMonitor()
    }

    fun setHpVol(v: Float, updateView: Boolean) {
        monitor.hpVol = v
        Prefs.hpVol = v
        if (updateView) ui.hpVol.value = v
        applyMonitor()
    }

    private fun applyMonitor() {
        sampler.rightOnly = monitor.split
        decks.forEach { it.refreshGains() }
    }

    // ---- looks --------------------------------------------------------------------------------

    private fun render() {
        for (s in 0 until FxBank.SLOTS) {
            sel[s].text = FxBank.NAMES[bank.effect[s]]
            Ui.style(on[s], ((bank.onMask shr s) and 1) == 1, fxColor)
        }
        ui.fxBeatLabel.text = FxBank.BEAT_NAMES[bank.beatIndex]
        Ui.style(ui.fxAssignA, (bank.assignMask and 1) != 0, ui.root.context.getColor(R.color.deck_a))
        Ui.style(ui.fxAssignB, (bank.assignMask and 2) != 0, ui.root.context.getColor(R.color.deck_b))
        Ui.style(ui.hpCueA, monitor.cue[0], hpColor)
        Ui.style(ui.hpCueB, monitor.cue[1], hpColor)
        Ui.style(ui.hpSplit, monitor.split, hpColor)
    }

    /** Make the FX and headphone controls learnable by MIDI. */
    fun register(l: MidiLearn) {
        for (s in 0 until FxBank.SLOTS) {
            l.addButton("fx.on$s", "FX ${s + 1} ON/OFF", on[s]) { if (it) toggle(s) }
            l.addButton("fx.sel$s", "FX ${s + 1} NEXT EFFECT", sel[s]) { if (it) cycle(s, 1) }
        }
        l.addValue("fx.level", "FX DEPTH", ui.fxLevel) { setLevel(it, true) }
        l.addButton("fx.beatdown", "FX BEAT <", ui.fxBeatDown) { if (it) beat(-1) }
        l.addButton("fx.beatup", "FX BEAT >", ui.fxBeatUp) { if (it) beat(1) }
        l.addButton("fx.assignA", "FX ASSIGN A", ui.fxAssignA) { if (it) toggleAssign(0) }
        l.addButton("fx.assignB", "FX ASSIGN B", ui.fxAssignB) { if (it) toggleAssign(1) }
        l.addButton("hp.cueA", "HEADPHONE CUE A", ui.hpCueA) { if (it) toggleCue(0) }
        l.addButton("hp.cueB", "HEADPHONE CUE B", ui.hpCueB) { if (it) toggleCue(1) }
        l.addButton("hp.split", "HEADPHONE SPLIT", ui.hpSplit) { if (it) toggleSplit() }
        l.addValue("hp.mix", "HEADPHONE MIX", ui.hpMix) { setHpMix(it, true) }
        l.addValue("hp.vol", "HEADPHONE LEVEL", ui.hpVol) { setHpVol(it, true) }
    }
}
