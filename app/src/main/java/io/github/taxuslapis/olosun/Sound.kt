package io.github.taxuslapis.olosun

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** How a knob turns: its range, its starting value and its steps. */
interface Scale {
    val min: Float
    val max: Float
    val preset: Float
    val log: Boolean // frequencies and times turn logarithmically
    val steps: Int // how many single steps span the knob

    /** Knob position 0..1 for a value, and back. */
    fun position(value: Float): Float {
        val v = value.coerceIn(min, max)
        return if (log) ln(v / min) / ln(max / min) else (v - min) / (max - min)
    }

    /** The value [n] single steps away: a percent, a semitone, a cent; a logarithmic knob moves about 3 %. */
    fun step(value: Float, n: Int): Float {
        val grid = (position(value) * steps).roundToInt() + n
        return value(grid.coerceIn(0, steps).toFloat() / steps)
    }

    fun value(position: Float): Float {
        val p = position.coerceIn(0f, 1f)
        return if (log) min * (max / min).pow(p) else min + (max - min) * p
    }
}

/** The knobs of the built-in synth, in the order of Synth::Param in synth.h. */
enum class SynthParam(
    override val min: Float,
    override val max: Float,
    override val preset: Float,
    override val log: Boolean = false,
    override val steps: Int = 100,
) : Scale {
    OSC1_WAVE(0f, 5f, 0f), OSC1_WIDTH(0.05f, 0.95f, 0.5f), OSC2_WAVE(0f, 5f, 0f), OSC2_WIDTH(0.05f, 0.95f, 0.5f),
    OSC2_SEMI(-36f, 36f, 0f, steps = 72), OSC2_FINE(-100f, 100f, 7f, steps = 200), OSC_MIX(0f, 1f, 0.5f), SUB(0f, 1f, 0.2f),
    F1_MODE(0f, 2f, 0f), F1_CUTOFF(20f, 20000f, 2500f, true), F1_RESO(0f, 1f, 0.2f),
    F2_MODE(0f, 2f, 0f), F2_CUTOFF(20f, 20000f, 18000f, true), F2_RESO(0f, 1f, 0f),
    ROUTING(0f, 1f, 0f), DRIVE(0f, 1f, 0.1f), ENV_AMOUNT(-6f, 6f, 2f, steps = 120), KEY_TRACK(0f, 1f, 0.5f),
    AMP_ATTACK(0.001f, 10f, 0.005f, true), AMP_DECAY(0.001f, 10f, 0.2f, true), AMP_SUSTAIN(0f, 1f, 0.8f),
    AMP_RELEASE(0.001f, 10f, 0.2f, true),
    FILTER_ATTACK(0.001f, 10f, 0.005f, true), FILTER_DECAY(0.001f, 10f, 0.35f, true), FILTER_SUSTAIN(0f, 1f, 0.2f),
    FILTER_RELEASE(0.001f, 10f, 0.3f, true),
    VOLUME(0f, 1f, 0.8f), OSC1_POS(0f, 1f, 0f), OSC2_POS(0f, 1f, 0f),
    UNISON(1f, 8f, 1f, steps = 7), UNI_DETUNE(0f, 1f, 0.3f), UNI_WIDTH(0f, 1f, 0.7f), FM(0f, 1f, 0f),
    LFO1_RATE(0.02f, 40f, 5f, true), LFO1_SHAPE(0f, 4f, 0f), LFO2_RATE(0.02f, 40f, 0.5f, true), LFO2_SHAPE(0f, 4f, 1f),
    MOD1_SOURCE(0f, 5f, 0f), MOD1_TARGET(0f, 9f, 0f), MOD1_AMOUNT(-1f, 1f, 0f, steps = 200),
    MOD2_SOURCE(0f, 5f, 0f), MOD2_TARGET(0f, 9f, 2f), MOD2_AMOUNT(-1f, 1f, 0f, steps = 200),
    MOD3_SOURCE(0f, 5f, 0f), MOD3_TARGET(0f, 9f, 4f), MOD3_AMOUNT(-1f, 1f, 0f, steps = 200),
    MOD4_SOURCE(0f, 5f, 0f), MOD4_TARGET(0f, 9f, 9f), MOD4_AMOUNT(-1f, 1f, 0f, steps = 200),
    DISTORTION(0f, 1f, 0f), CHORUS(0f, 1f, 0f), CHORUS_RATE(0.05f, 8f, 0.8f, true), PHASER(0f, 1f, 0f),
    PHASER_RATE(0.02f, 8f, 0.3f, true),
    ARP_MODE(0f, 5f, 0f), ARP_RATE(0f, 3f, 2f), ARP_OCTAVES(1f, 4f, 1f, steps = 3), ARP_GATE(0.05f, 1f, 0.5f);
}

/** Samples per cycle; a wavetable is several of these in a row. Matches Wavetable::kSize. */
const val WAVE_SIZE = 2048
private const val MAX_FRAMES = 256
const val MAX_WAVE_BYTES = 8 * 1024 * 1024

/** An own waveform. [id] is the hash of the samples, so equal waves are equal and stored once. */
class Wave(val name: String, val samples: FloatArray) {
    val frames get() = samples.size / WAVE_SIZE
    val id: String = MessageDigest.getInstance("SHA-1").digest(samples.toBytes()).joinToString("") { "%02x".format(it) }
    override fun equals(other: Any?) = other is Wave && other.id == id && other.name == name
    override fun hashCode() = id.hashCode()
}

fun FloatArray.toBytes(): ByteArray =
    ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(this) }.array()

fun ByteArray.toFloats(): FloatArray =
    FloatArray(size / 4).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }

data class Sound(
    val params: List<Float> = SynthParam.entries.map { it.preset },
    val wave1: Wave? = null,
    val wave2: Wave? = null,
) {
    operator fun get(p: SynthParam) = params[p.ordinal]
    fun with(p: SynthParam, value: Float) =
        copy(params = params.toMutableList().also { it[p.ordinal] = value.coerceIn(p.min, p.max) })
}

/** Own starting points; loaded waves stay in place. */
enum class Preset(private vararg val changes: Pair<SynthParam, Float>) {
    PLUCK,
    LEAD(
        SynthParam.OSC2_FINE to 14f, SynthParam.F1_CUTOFF to 6000f, SynthParam.ENV_AMOUNT to 1f,
        SynthParam.AMP_SUSTAIN to 0.9f, SynthParam.AMP_RELEASE to 0.35f, SynthParam.FILTER_SUSTAIN to 0.6f,
        SynthParam.OSC1_WAVE to 5f, SynthParam.OSC2_WAVE to 5f, SynthParam.CHORUS to 0.25f,
        SynthParam.MOD1_SOURCE to 1f, SynthParam.MOD1_AMOUNT to 0.07f, // a light vibrato
    ),
    PAD(
        SynthParam.F1_CUTOFF to 900f, SynthParam.ENV_AMOUNT to 1.5f, SynthParam.AMP_ATTACK to 0.8f,
        SynthParam.AMP_RELEASE to 1.8f, SynthParam.FILTER_ATTACK to 1.2f, SynthParam.FILTER_DECAY to 2f,
        SynthParam.FILTER_SUSTAIN to 0.7f, SynthParam.FILTER_RELEASE to 1.8f, SynthParam.UNISON to 4f, SynthParam.CHORUS to 0.5f,
        SynthParam.MOD1_SOURCE to 2f, SynthParam.MOD1_TARGET to 2f, SynthParam.MOD1_AMOUNT to 0.15f,
    ),
    BASS(
        SynthParam.OSC2_WAVE to 1f, SynthParam.OSC2_SEMI to -12f, SynthParam.SUB to 0.6f, SynthParam.F1_CUTOFF to 250f,
        SynthParam.DRIVE to 0.4f, SynthParam.ENV_AMOUNT to 3f, SynthParam.FILTER_DECAY to 0.25f,
        SynthParam.AMP_RELEASE to 0.08f,
    ),
    ACID(
        SynthParam.OSC_MIX to 0f, SynthParam.SUB to 0f, SynthParam.F1_CUTOFF to 300f, SynthParam.F1_RESO to 0.85f,
        SynthParam.F2_CUTOFF to 4000f, SynthParam.DRIVE to 0.6f, SynthParam.ENV_AMOUNT to 3.5f,
        SynthParam.FILTER_DECAY to 0.18f, SynthParam.FILTER_SUSTAIN to 0f, SynthParam.AMP_RELEASE to 0.05f,
    ),
    SEQUENCE(
        SynthParam.OSC1_WAVE to 1f, SynthParam.OSC1_WIDTH to 0.3f, SynthParam.F1_CUTOFF to 700f,
        SynthParam.F1_RESO to 0.45f, SynthParam.ENV_AMOUNT to 3f, SynthParam.FILTER_DECAY to 0.15f,
        SynthParam.AMP_RELEASE to 0.1f, SynthParam.ARP_MODE to 3f, SynthParam.ARP_OCTAVES to 2f,
        SynthParam.MOD1_SOURCE to 2f, SynthParam.MOD1_TARGET to 2f, SynthParam.MOD1_AMOUNT to 0.3f,
        SynthParam.LFO2_RATE to 0.12f,
    );

    fun applyTo(sound: Sound) =
        changes.fold(sound.copy(params = Sound().params)) { s, (p, v) -> s.with(p, v) }
}

/** The samples of a WAV file: [read] gives channel c of frame i in -1..1. */
class Wav(val rate: Int, val channels: Int, val frames: Int, val read: (i: Int, c: Int) -> Float)

/** Throws IllegalArgumentException for anything but uncompressed WAV. */
fun parseWav(file: ByteArray): Wav {
    val b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
    fun tag(at: Int) = String(file, at, 4, Charsets.US_ASCII)
    require(file.size > 44 && tag(0) == "RIFF" && tag(8) == "WAVE") { "not a WAV file" }
    var format = 0
    var channels = 0
    var rate = 0
    var bits = 0
    var at = 12
    while (at + 8 <= file.size) {
        val size = b.getInt(at + 4)
        require(size >= 0) { "damaged WAV file" }
        val body = at + 8
        when (tag(at)) {
            "fmt " -> {
                require(size >= 16 && size <= file.size - body) { "damaged WAV file" }
                format = b.getShort(body).toInt() and 0xffff
                channels = b.getShort(body + 2).toInt()
                rate = b.getInt(body + 4)
                bits = b.getShort(body + 14).toInt()
                if (format == 0xfffe && size >= 26) format = b.getShort(body + 24).toInt() // extensible
            }
            "data" -> {
                require((format == 1 && bits in listOf(8, 16, 24, 32)) || (format == 3 && bits == 32)) {
                    "unsupported sample format"
                }
                require(channels in 1..8) { "unsupported channel count" }
                val width = bits / 8
                val step = width * channels
                val pcm = format == 1
                return Wav(rate, channels, minOf(size, file.size - body) / step) { i, c ->
                    val p = body + i * step + c * width
                    when {
                        !pcm -> b.getFloat(p)
                        bits == 8 -> ((file[p].toInt() and 0xff) - 128) / 128f
                        bits == 16 -> b.getShort(p) / 32768f
                        bits == 24 -> ((file[p].toInt() and 0xff) or ((file[p + 1].toInt() and 0xff) shl 8) or
                            (file[p + 2].toInt() shl 16)) / 8388608f
                        else -> b.getInt(p) / 2147483648f
                    }
                }
            }
        }
        if (size > file.size - body) break // also keeps the offset from overflowing
        at = body + size + (size and 1)
    }
    throw IllegalArgumentException("no sound data")
}

/**
 * Reads a WAV file as a waveform: a short file is one cycle, a multiple of [WAVE_SIZE] samples a wavetable.
 * Only the first channel counts. Throws IllegalArgumentException for anything else.
 */
fun readWave(name: String, file: ByteArray): Wave {
    val wav = parseWav(file)
    return toWave(name, wav.frames) { wav.read(it, 0) }
}

private fun toWave(name: String, count: Int, sample: (Int) -> Float): Wave {
    val samples = if (count == WAVE_SIZE || (count > 2 * WAVE_SIZE - 1 && count % WAVE_SIZE == 0)) {
        require(count / WAVE_SIZE <= MAX_FRAMES) { "more than $MAX_FRAMES frames" }
        FloatArray(count, sample)
    } else {
        require(count in 2 until 2 * WAVE_SIZE) { "neither a single cycle nor a wavetable" }
        FloatArray(WAVE_SIZE) { i ->
            val x = i * count.toFloat() / WAVE_SIZE
            val j = x.toInt()
            sample(j) + (sample((j + 1) % count) - sample(j)) * (x - j)
        }
    }
    val peak = samples.fold(0f) { max, v -> maxOf(max, abs(v)) }
    require(peak > 1e-4f && peak.isFinite()) { "the file is silent or damaged" }
    for (i in samples.indices) samples[i] /= peak
    return Wave(name, samples)
}
