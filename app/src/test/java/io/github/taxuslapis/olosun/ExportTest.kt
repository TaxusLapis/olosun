package io.github.taxuslapis.olosun

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class ExportTest {
    private val song = Song(tempo = 120).addTrack("s", Kind.INSTRUMENT).addClip(1, 0) // one bar: two seconds

    @Test fun theHeaderReadsBackAsTheSameFile() {
        val bytes = ByteArray(6).also { to24Bit(floatArrayOf(0.5f, -2f), 2, it) }
        val wav = parseWav(wavHeader(1, 44100) + bytes)
        assertEquals(listOf(44100, 2, 1), listOf(wav.rate, wav.channels, wav.frames))
        assertEquals(0.5f, wav.read(0, 0), 1e-6f)
        assertEquals(-1f, wav.read(0, 1), 1e-6f) // clipped, not wrapped round
    }

    @Test fun theFileEndsAfterTheSongOnceItIsQuiet() {
        val out = ByteArrayOutputStream()
        val frames = renderSong(song, 48000, out) { it.fill(0f) }
        assertEquals(96000 + 2048, frames)
        assertEquals(frames * 6, out.size())
    }

    @Test fun anEndlessTailIsCutAfterTenSeconds() {
        val frames = renderSong(song, 48000, ByteArrayOutputStream()) { it.fill(0.5f) }
        assertEquals(96000 + 480000, frames, 2048)
    }

    private fun assertEquals(expected: Int, actual: Int, within: Int) =
        assertEquals(expected.toDouble(), actual.toDouble(), within.toDouble())
}
