package io.github.taxuslapis.olosun

/** The effects of a track, in the order of TrackFx::Param in fx.h. Their presets leave the sound untouched. */
enum class FxParam(
    override val min: Float,
    override val max: Float,
    override val preset: Float,
    override val log: Boolean = false,
    override val steps: Int = 100,
) : Scale {
    EQ_LOW(-18f, 18f, 0f, steps = 72), EQ_MID(-18f, 18f, 0f, steps = 72), EQ_MID_FREQ(100f, 8000f, 1000f, true),
    EQ_HIGH(-18f, 18f, 0f, steps = 72),
    COMP_THRESHOLD(-48f, 0f, 0f, steps = 48), COMP_RATIO(1f, 20f, 4f, true), COMP_ATTACK(0.001f, 0.2f, 0.01f, true),
    COMP_RELEASE(0.02f, 1f, 0.15f, true), COMP_GAIN(0f, 24f, 0f, steps = 48),
    DELAY_MIX(0f, 1f, 0f), DELAY_TIME(0f, 4f, 1f, steps = 4), DELAY_FEEDBACK(0f, 0.9f, 0.35f),
    REVERB_MIX(0f, 1f, 0f), REVERB_SIZE(0f, 1f, 0.5f), REVERB_DAMP(0f, 1f, 0.5f);

    companion object {
        /** Where the limiter on the sum starts, in dB. */
        const val CEILING = -0.3f
    }
}

/** The limiter's knob. */
object CeilingScale : Scale {
    override val min = -24f
    override val max = 0f
    override val preset = FxParam.CEILING
    override val log = false
    override val steps = 240
}

const val PADS = 10 // matches DrumKit::kPads; pad order is drumKeys in PianoRoll.kt

/** The settings of one drum pad, in the order of DrumKit::Param in drums.h. */
enum class PadParam(
    override val min: Float,
    override val max: Float,
    override val preset: Float,
    override val steps: Int = 100,
) : Scale {
    LEVEL(0f, 1f, 0.8f), TUNE(-24f, 24f, 0f, 48), DECAY(0.02f, 1f, 1f, 98), PAN(-1f, 1f, 0f, 200);

    override val log get() = false
}

/** A drum pad; without a [sample] of its own it plays the built-in sound. */
data class Pad(val params: List<Float> = PadParam.entries.map { it.preset }, val sample: Sample? = null) {
    operator fun get(p: PadParam) = params[p.ordinal]
    fun with(p: PadParam, value: Float) =
        copy(params = params.toMutableList().also { it[p.ordinal] = value.coerceIn(p.min, p.max) })
}
