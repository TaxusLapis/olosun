package io.github.taxuslapis.olosun

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

private const val BLOCK = 2048 // frames
private const val TAIL_SECONDS = 10 // at most, for echoes and reverb after the last clip
private const val SILENCE = 0.001f // -60 dB

/** Header of a 24-bit stereo WAV file holding [frames] frames. */
fun wavHeader(frames: Int, rate: Int): ByteArray {
    val data = frames * 6
    val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
    b.putShort(1).putShort(2).putInt(rate).putInt(rate * 6).putShort(6).putShort(24)
    b.put("data".toByteArray()).putInt(data)
    return b.array()
}

/** [samples] as 24-bit little-endian into [out], which holds three bytes for each. */
fun to24Bit(samples: FloatArray, count: Int, out: ByteArray) {
    for (i in 0 until count) {
        val v = (samples[i].coerceIn(-1f, 1f) * 8388607).roundToInt()
        out[3 * i] = v.toByte()
        out[3 * i + 1] = (v shr 8).toByte()
        out[3 * i + 2] = (v shr 16).toByte()
    }
}

/** Frames until the last clip ends. */
fun Song.lengthFrames(rate: Int): Int = (end().toDouble() * 60 * rate / (tempo * PPQ)).toInt()

/**
 * Writes [song], which the engine already holds, as PCM to [out] and returns the number of frames:
 * up to the end of the last clip, then until the effects have died away. [render] fills the next block.
 */
fun renderSong(song: Song, rate: Int, out: OutputStream, render: (FloatArray) -> Unit): Int {
    val block = FloatArray(BLOCK * 2)
    val bytes = ByteArray(BLOCK * 2 * 3)
    val length = song.lengthFrames(rate)
    var frames = 0
    while (frames < length + TAIL_SECONDS * rate) {
        render(block)
        val count = if (frames < length) minOf(BLOCK, length - frames) else BLOCK
        to24Bit(block, count * 2, bytes)
        out.write(bytes, 0, count * 6)
        val past = frames >= length
        frames += count
        if (past && block.all { abs(it) < SILENCE }) break
    }
    return frames
}
