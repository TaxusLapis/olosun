package io.github.taxuslapis.olosun

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SoundTest {
    @get:Rule val folder = TemporaryFolder()

    /** A minimal RIFF file; [format] 1 = integer PCM, 3 = float. */
    private fun wav(format: Int, channels: Int, bits: Int, data: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(format.toShort()).putShort(channels.toShort()).putInt(48000).putInt(48000 * channels * bits / 8)
        b.putShort((channels * bits / 8).toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(data.size)
        return b.put(data).array()
    }

    private fun shorts(count: Int, value: (Int) -> Int) =
        ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> repeat(count) { b.putShort(value(it).toShort()) } }.array()

    @Test fun aShortFileIsOneCycleStretchedAndNormalised() {
        val wave = readWave("a.wav", wav(1, 1, 16, shorts(4) { listOf(0, 8192, 0, -8192)[it] }))
        assertEquals(WAVE_SIZE, wave.samples.size)
        assertEquals(1f, wave.samples[WAVE_SIZE / 4], 1e-3f)
        assertEquals(-1f, wave.samples[3 * WAVE_SIZE / 4], 1e-3f)
        assertEquals(0.5f, wave.samples[WAVE_SIZE / 8], 1e-3f)
    }

    @Test fun multiplesOfAFrameAreAWavetableAndStereoUsesTheLeftSide() {
        val data = ByteBuffer.allocate(2 * WAVE_SIZE * 8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(2 * WAVE_SIZE) { data.putFloat(if (it < WAVE_SIZE) 0.5f else -0.5f).putFloat(9f) }
        val wave = readWave("t.wav", wav(3, 2, 32, data.array()))
        assertEquals(2, wave.frames)
        assertEquals(1f, wave.samples[0], 1e-6f)
        assertEquals(-1f, wave.samples[WAVE_SIZE], 1e-6f)
    }

    @Test fun otherFilesAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { readWave("x", ByteArray(100)) }
        assertThrows(IllegalArgumentException::class.java) { readWave("x", wav(1, 1, 16, shorts(5000) { it })) } // a recording
        assertThrows(IllegalArgumentException::class.java) { readWave("x", wav(1, 1, 16, shorts(100) { 0 })) } // silence
    }

    @Test fun knobPositionsRoundTripAndCutoffIsLogarithmic() {
        for (p in SynthParam.entries) assertEquals(p.name, p.preset, p.value(p.position(p.preset)), p.max / 1000)
        assertEquals(632.46f, SynthParam.F1_CUTOFF.value(0.5f), 1f)
    }

    @Test fun theSoundAndItsWaveAreSavedWithTheProject() {
        val wave = readWave("eigene", wav(1, 1, 16, shorts(600) { it * 20 - 6000 }))
        val sound = Sound().with(SynthParam.F1_CUTOFF, 800f).copy(wave2 = wave)
        val song = Song(tracks = listOf(Track(1, "a", Kind.INSTRUMENT, sound = sound)))
        val store = ProjectStore(folder.root)
        store.save("p", song)
        val loaded = store.load("p").tracks[0].sound
        assertEquals(800f, loaded[SynthParam.F1_CUTOFF])
        assertEquals("eigene", loaded.wave2?.name)
        assertEquals(wave.samples.toList(), loaded.wave2?.samples?.toList())
        assertEquals(song, store.load("p"))
    }

    @Test fun projectsFromBeforeTheSynthGetTheDefaultSound() {
        val old = JSONObject(Song().addTrack("a", Kind.INSTRUMENT).toJson().toString())
        old.getJSONArray("tracks").getJSONObject(0).remove("sound")
        assertEquals(Sound(), songFromJson(old).tracks[0].sound)
    }

    @Test fun oneStepMovesTheValueByItsOwnUnit() {
        assertEquals(8f, SynthParam.OSC2_SEMI.step(7f, 1), 1e-4f)
        assertEquals(-3f, SynthParam.OSC2_SEMI.step(-2f, -1), 1e-4f)
        assertEquals(8f, SynthParam.OSC2_FINE.step(7f, 1), 1e-3f)       // cents
        assertEquals(0.51f, SynthParam.SUB.step(0.5f, 1), 1e-4f)         // one percent
        assertEquals(3f, SynthParam.UNISON.step(2f, 1), 1e-4f)
        assertEquals(2.1f, SynthParam.ENV_AMOUNT.step(2f, 1), 1e-3f)     // a tenth of an octave
    }

    @Test fun stepsStopAtTheEndsAndStayOnTheGrid() {
        assertEquals(1f, SynthParam.SUB.step(1f, 3), 0f)
        assertEquals(0f, SynthParam.SUB.step(0.02f, -5), 0f)
        assertEquals(0.19f, SynthParam.SUB.step(0.1799f, 1), 1e-4f)      // snaps to the grid first
        val up = SynthParam.F1_CUTOFF.step(2500f, 1)
        assertEquals(true, up > 2500f && up < 2800f)                     // about 3 % on a logarithmic knob
        assertEquals(true, SynthParam.F1_CUTOFF.step(up, -1) in 2400f..2600f)
    }
}
