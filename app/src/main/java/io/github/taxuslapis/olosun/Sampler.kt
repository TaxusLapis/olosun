package io.github.taxuslapis.olosun

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

const val SAMPLE_RATE = 48000 // matches Sample::kRate
const val MAX_SAMPLE_SECONDS = 30
const val MAX_SAMPLE_BYTES = 24 * 1024 * 1024
const val MAX_ZONES = 32
/** Floats of recordings one project may hold, about four minutes of stereo; more would not fit in memory. */
const val MAX_PROJECT_SAMPLES = 24_000_000

/** How much of [MAX_PROJECT_SAMPLES] is taken; a recording used twice counts once. */
fun Song.sampleSize(): Int =
    tracks.flatMap { t -> t.zones.map { it.sample } + t.kit.mapNotNull { it.sample } }.distinct().sumOf { it.data.size }

/** A recording at [SAMPLE_RATE], one channel or two interleaved. Equal recordings are stored once. */
class Sample(val name: String, val data: FloatArray, val channels: Int) {
    val frames get() = data.size / channels
    val id: String = MessageDigest.getInstance("SHA-1").digest(data.toBytes()).joinToString("") { "%02x".format(it) }
    override fun equals(other: Any?) =
        other is Sample && other.id == id && other.name == name && other.channels == channels
    override fun hashCode() = id.hashCode()
}

/** A WAV file as a sample: the first two channels, brought to [SAMPLE_RATE]. */
fun readSample(name: String, file: ByteArray): Sample {
    val wav = parseWav(file)
    require(wav.rate in 4000..384000) { "unsupported sample rate" }
    require(wav.frames >= 2) { "no sound data" }
    require(wav.frames.toLong() <= MAX_SAMPLE_SECONDS.toLong() * wav.rate) { "longer than $MAX_SAMPLE_SECONDS seconds" }
    val channels = minOf(wav.channels, 2)
    val frames = (wav.frames.toLong() * SAMPLE_RATE / wav.rate).toInt().coerceAtLeast(2)
    val data = FloatArray(frames * channels)
    // shortcut: linear resampling; files above 48 kHz can alias a little
    for (i in 0 until frames) {
        val x = i.toDouble() * wav.rate / SAMPLE_RATE
        val j = x.toInt().coerceAtMost(wav.frames - 1)
        val next = minOf(j + 1, wav.frames - 1)
        val part = (x - j).toFloat()
        for (c in 0 until channels) {
            val a = wav.read(j, c)
            val v = a + (wav.read(next, c) - a) * part
            data[i * channels + c] = if (v.isFinite()) v.coerceIn(-4f, 4f) else 0f
        }
    }
    require(data.any { abs(it) > 1e-4f }) { "the file is silent or damaged" }
    return Sample(name.substringBeforeLast('.').ifEmpty { name }.take(60), data, channels)
}

/** The settings of one zone, in the order of Zone::Param in sample.h. */
enum class ZoneParam(
    override val min: Float,
    override val max: Float,
    override val preset: Float,
    override val steps: Int = 100,
) : Scale {
    ROOT(0f, 127f, 60f, 127), TUNE(-100f, 100f, 0f, 200),
    KEY_LOW(0f, 127f, 0f, 127), KEY_HIGH(0f, 127f, 127f, 127), VEL_LOW(1f, 127f, 1f, 126), VEL_HIGH(1f, 127f, 127f, 126),
    VOLUME(0f, 1f, 1f), PAN(-1f, 1f, 0f, 200),
    START(0f, 1f, 0f, 1000), END(0f, 1f, 1f, 1000), LOOP_START(0f, 1f, 0f, 1000), LOOP_END(0f, 1f, 1f, 1000),
    LOOP_MODE(0f, 2f, 0f, 2), REVERSE(0f, 1f, 0f, 1), CROSSFADE(0f, 1f, 0f);

    override val log get() = false
}

data class Zone(val sample: Sample, val params: List<Float> = ZoneParam.entries.map { it.preset }) {
    operator fun get(p: ZoneParam) = params[p.ordinal]

    /** Low stays at or below high, and start before end, by taking the other one along. */
    fun with(p: ZoneParam, value: Float): Zone {
        val next = params.toMutableList()
        val v = value.coerceIn(p.min, p.max)
        next[p.ordinal] = v
        for ((low, high) in pairs) {
            if (p == low && v > next[high.ordinal]) next[high.ordinal] = v
            if (p == high && v < next[low.ordinal]) next[low.ordinal] = v
        }
        return copy(params = next)
    }

    private companion object {
        val pairs = listOf(
            ZoneParam.KEY_LOW to ZoneParam.KEY_HIGH, ZoneParam.VEL_LOW to ZoneParam.VEL_HIGH,
            ZoneParam.START to ZoneParam.END, ZoneParam.LOOP_START to ZoneParam.LOOP_END,
        )
    }
}

/** A sampler track starts with the filter open and the sample played as it is. */
fun samplerSound() = listOf(
    SynthParam.F1_CUTOFF to 20000f, SynthParam.F1_RESO to 0f, SynthParam.ENV_AMOUNT to 0f, SynthParam.DRIVE to 0f,
    SynthParam.KEY_TRACK to 0f, SynthParam.AMP_ATTACK to 0.001f, SynthParam.AMP_SUSTAIN to 1f,
    SynthParam.AMP_RELEASE to 0.08f,
).fold(Sound()) { sound, (p, v) -> sound.with(p, v) }

private val noteInName = Regex("(?<![A-Za-z])([A-Ga-g])([#b]?)(-1|[0-9])(?![0-9])")

/** The key a file name like "Piano F#3" says it was recorded at (C4 = 60), or null. */
fun keyFromName(name: String): Int? {
    val match = noteInName.findAll(name).lastOrNull() ?: return null
    val (letter, sign, octave) = match.destructured
    val semitone = intArrayOf(9, 11, 0, 2, 4, 5, 7)[letter.uppercase()[0] - 'A']
    val shift = when (sign) { "#" -> 1; "b" -> -1; else -> 0 }
    return ((octave.toInt() + 1) * 12 + semitone + shift).takeIf { it in 0..127 }
}

/** Shares the keyboard out: each zone reaches halfway to the next root; zones with one root stay together. */
fun List<Zone>.spread(): List<Zone> {
    val roots = map { it[ZoneParam.ROOT].roundToInt() }.distinct().sorted()
    return map { zone ->
        val i = roots.indexOf(zone[ZoneParam.ROOT].roundToInt())
        val low = if (i == 0) 0 else (roots[i - 1] + roots[i]) / 2 + 1
        val high = if (i == roots.lastIndex) 127 else (roots[i] + roots[i + 1]) / 2
        zone.with(ZoneParam.KEY_LOW, low.toFloat()).with(ZoneParam.KEY_HIGH, high.toFloat())
    }
}

/**
 * New zones for [samples], rooted where their names say. Into an empty sampler they are spread over the
 * keyboard; later ones only take their own key, so that they do not cover what is set up already.
 */
fun List<Zone>.plusSamples(samples: List<Sample>): List<Zone> {
    val added = samples.take(MAX_ZONES - size).map { sample ->
        val key = (keyFromName(sample.name) ?: 60).toFloat()
        val zone = Zone(sample).with(ZoneParam.ROOT, key)
        if (isEmpty()) zone else zone.with(ZoneParam.KEY_LOW, key).with(ZoneParam.KEY_HIGH, key)
    }
    return if (isEmpty()) added.spread() else this + added
}
