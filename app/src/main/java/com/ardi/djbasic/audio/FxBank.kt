package com.ardi.djbasic.audio

/**
 * State of the Beat FX section, shared by both decks' processors.
 * Three slots, each holding one effect, one depth knob, one beat length and an A/B assign.
 */
class FxBank {
    /** Depth knob, 0..1. */
    @Volatile
    var level = 0.5f

    @Volatile
    var beatIndex = 3

    /** Bit n set = slot n is on. */
    @Volatile
    var onMask = 0

    /** Bit 0 = deck A, bit 1 = deck B. */
    @Volatile
    var assignMask = 3

    /** Effect id in each of the three slots. */
    val effect = intArrayOf(0, 2, 4)

    companion object {
        const val SLOTS = 3
        val NAMES = arrayOf(
            "ECHO", "PING", "REVERB", "TAPE", "FLANGE", "PHASE", "GATE", "ROLL",
            "CRUSH", "SPACE", "PAN", "WOBBLE", "ROBOT", "SWEEP", "NOISE",
        )
        val BEAT_VALUES = doubleArrayOf(0.125, 0.25, 0.5, 1.0, 2.0, 4.0, 8.0)
        val BEAT_NAMES = arrayOf("1/8", "1/4", "1/2", "1", "2", "4", "8")

        fun create(id: Int, rate: Double): BeatEffect = when (id) {
            0 -> EchoFx(rate, false)
            1 -> EchoFx(rate, true)
            2 -> ReverbFx(rate)
            3 -> TapeFx(rate)
            4 -> FlangerFx(rate)
            5 -> PhaserFx(rate)
            6 -> GateFx(rate)
            7 -> RollFx(rate)
            8 -> CrushFx(rate)
            9 -> SpaceFx(rate)
            10 -> PanFx(rate)
            11 -> WobbleFx(rate, false)
            12 -> RobotFx(rate)
            13 -> WobbleFx(rate, true)
            else -> NoiseFx(rate)
        }
    }
}
