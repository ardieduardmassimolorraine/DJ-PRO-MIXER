package com.ardi.djbasic

/**
 * Pioneer DDJ-SB3 (Serato layout) -> app actions.
 *
 * Deck 1 and deck 2 arrive on MIDI channels 1 and 2 (status 0x90/0xB0 + 0/1).
 * Browse/load and crossfader arrive on channel 7 (0x96 / 0xB6).
 * Faders and knobs are 14-bit: CC n is the MSB, CC n+0x20 is the LSB.
 *
 * If a control does nothing or goes the wrong way on your unit, the app shows the
 * last raw MIDI message in the top bar. Change the constants below to match it.
 */
class MidiMapper(private val actions: Actions) {

    interface Actions {
        fun play(deck: Int)
        fun cue(deck: Int, down: Boolean)
        fun load(deck: Int)

        /** fader: 1 = top of the slider. */
        fun tempo(deck: Int, fader: Float)
        fun volume(deck: Int, v: Float)

        /** band: 0 = low, 1 = mid, 2 = high. */
        fun eq(deck: Int, band: Int, v: Float)
        fun crossfader(v: Float)
    }

    private val msb = HashMap<Int, Int>()

    fun onMessage(status: Int, d1: Int, d2: Int) {
        val ch = status and 0x0F
        when (status and 0xF0) {
            0x90 -> note(ch, d1, d2 > 0)
            0x80 -> note(ch, d1, false)
            0xB0 -> control(ch, d1, d2)
        }
    }

    private fun note(ch: Int, note: Int, down: Boolean) {
        if (ch == 0 || ch == 1) {
            when (note) {
                NOTE_PLAY -> if (down) actions.play(ch)
                NOTE_CUE -> actions.cue(ch, down)
            }
        } else if (ch == CH_GLOBAL && down) {
            when (note) {
                NOTE_LOAD_A -> actions.load(0)
                NOTE_LOAD_B -> actions.load(1)
            }
        }
    }

    private fun control(ch: Int, cc: Int, value: Int) {
        val isLsb = cc in 0x20..0x3F
        val base = if (isLsb) cc - 0x20 else cc
        val key = (ch shl 8) or base
        val norm: Float
        if (isLsb) {
            val hi = msb[key] ?: return
            norm = ((hi shl 7) or value) / 16383f
        } else {
            msb[key] = value
            norm = value / 127f
        }

        if (ch == 0 || ch == 1) {
            when (base) {
                CC_TEMPO -> actions.tempo(ch, if (TEMPO_RAW_ZERO_IS_TOP) 1f - norm else norm)
                CC_FADER -> actions.volume(ch, norm)
                CC_EQ_HIGH -> actions.eq(ch, 2, norm)
                CC_EQ_MID -> actions.eq(ch, 1, norm)
                CC_EQ_LOW -> actions.eq(ch, 0, norm)
            }
        } else if (ch == CH_GLOBAL && base == CC_CROSSFADER) {
            actions.crossfader(norm)
        }
    }

    companion object {
        // Set to false if the tempo slider moves the wrong way on your unit.
        private const val TEMPO_RAW_ZERO_IS_TOP = true

        private const val CH_GLOBAL = 6

        private const val NOTE_PLAY = 0x0B
        private const val NOTE_CUE = 0x0C
        private const val NOTE_LOAD_A = 0x46
        private const val NOTE_LOAD_B = 0x47

        private const val CC_TEMPO = 0x00
        private const val CC_FADER = 0x13
        private const val CC_EQ_HIGH = 0x07
        private const val CC_EQ_MID = 0x0B
        private const val CC_EQ_LOW = 0x0F
        private const val CC_CROSSFADER = 0x1F
    }
}
