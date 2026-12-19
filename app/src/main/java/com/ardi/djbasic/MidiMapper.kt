package com.ardi.djbasic

/**
 * Pioneer DDJ-SB3 (Serato layout) -> app actions.
 *
 * Deck 1 and deck 2 arrive on MIDI channels 1 and 2 (status 0x90/0xB0 + 0/1).
 * Browse/load, crossfader and filters arrive on channel 7 (0x96 / 0xB6).
 * Performance pads arrive on channel 8 (deck 1) and channel 10 (deck 2).
 * Faders and knobs are 14-bit: CC n is the MSB, CC n+0x20 is the LSB.
 *
 * Play, cue, tempo, channel fader, EQ, crossfader and load are confirmed on a real unit.
 * Sync, trim, filter, jog and pads are best guesses from Pioneer's usual layout.
 * The top bar shows the last raw MIDI message, so any constant below can be corrected.
 */
class MidiMapper(private val actions: Actions) {

    interface Actions {
        fun play(deck: Int)
        fun cue(deck: Int, down: Boolean)
        fun load(deck: Int)
        fun sync(deck: Int)
        fun pad(deck: Int, index: Int, down: Boolean)
        fun jog(deck: Int, delta: Int)

        /** fader: 1 = top of the slider. */
        fun tempo(deck: Int, fader: Float)
        fun volume(deck: Int, v: Float)
        fun trim(deck: Int, v: Float)
        fun filter(deck: Int, v: Float)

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
                NOTE_SYNC -> if (down) actions.sync(ch)
            }
        } else if (ch == CH_GLOBAL && down) {
            when (note) {
                NOTE_LOAD_A -> actions.load(0)
                NOTE_LOAD_B -> actions.load(1)
            }
        } else if ((ch == CH_PADS_A || ch == CH_PADS_B) && note in 0..7) {
            actions.pad(if (ch == CH_PADS_A) 0 else 1, note, down)
        }
    }

    private fun control(ch: Int, cc: Int, value: Int) {
        if ((ch == 0 || ch == 1) && (cc == CC_JOG_A || cc == CC_JOG_B)) {
            actions.jog(ch, value - 64)
            return
        }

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
                CC_TRIM -> actions.trim(ch, norm)
                CC_EQ_HIGH -> actions.eq(ch, 2, norm)
                CC_EQ_MID -> actions.eq(ch, 1, norm)
                CC_EQ_LOW -> actions.eq(ch, 0, norm)
            }
        } else if (ch == CH_GLOBAL) {
            when (base) {
                CC_CROSSFADER -> actions.crossfader(norm)
                CC_FILTER_A -> actions.filter(0, norm)
                CC_FILTER_B -> actions.filter(1, norm)
            }
        }
    }

    companion object {
        // Set to false if the tempo slider moves the wrong way on your unit.
        private const val TEMPO_RAW_ZERO_IS_TOP = true

        private const val CH_GLOBAL = 6
        private const val CH_PADS_A = 7
        private const val CH_PADS_B = 9

        private const val NOTE_PLAY = 0x0B
        private const val NOTE_CUE = 0x0C
        private const val NOTE_SYNC = 0x58
        private const val NOTE_LOAD_A = 0x46
        private const val NOTE_LOAD_B = 0x47

        private const val CC_TEMPO = 0x00
        private const val CC_TRIM = 0x04
        private const val CC_EQ_HIGH = 0x07
        private const val CC_EQ_MID = 0x0B
        private const val CC_EQ_LOW = 0x0F
        private const val CC_FADER = 0x13
        private const val CC_CROSSFADER = 0x1F
        private const val CC_FILTER_A = 0x17
        private const val CC_FILTER_B = 0x18
        private const val CC_JOG_A = 0x22
        private const val CC_JOG_B = 0x21
    }
}
