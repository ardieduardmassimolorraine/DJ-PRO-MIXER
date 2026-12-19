package com.ardi.djbasic

/**
 * Headphone monitoring state shared by both decks.
 *
 * Android gives the app one stereo output, so cue works in two ways:
 *  - mix mode: the ears hear a blend of the cued decks and the master (HP MIX knob);
 *  - split mode: left ear = cue only, right ear = master only (for a splitter cable or one earbud each).
 */
class Monitor {
    @Volatile
    var hpMix = 0.5f

    @Volatile
    var hpVol = 0.8f

    @Volatile
    var split = false

    val cue = BooleanArray(2)

    fun anyCue(): Boolean = cue[0] || cue[1]
}
