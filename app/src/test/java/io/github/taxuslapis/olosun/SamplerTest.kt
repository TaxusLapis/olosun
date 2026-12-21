package io.github.taxuslapis.olosun

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SamplerTest {
    @get:Rule val folder = TemporaryFolder()

    private fun wav(rate: Int, channels: Int, frames: Int, value: (Int, Int) -> Int): ByteArray {
        val data = frames * channels * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        b.putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(data)
        repeat(frames) { i -> repeat(channels) { c -> b.putShort(value(i, c).toShort()) } }
        return b.array()
    }

    private fun sample(name: String) = Sample(name, floatArrayOf(0.5f, -0.5f), 1)

    @Test fun aSampleKeepsItsSidesAndIsBroughtTo48Kilohertz() {
        val s = readSample("Piano C3.wav", wav(24000, 2, 1000) { _, c -> if (c == 0) 16384 else -8192 })
        assertEquals("Piano C3", s.name)
        assertEquals(2, s.channels)
        assertEquals(2000, s.frames)
        assertEquals(0.5f, s.data[0], 1e-3f)
        assertEquals(-0.25f, s.data[1], 1e-3f)
    }

    @Test fun brokenSilentAndOverlongFilesAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { readSample("x", ByteArray(100)) }
        assertThrows(IllegalArgumentException::class.java) { readSample("x", wav(48000, 1, 100) { _, _ -> 0 }) }
        assertThrows(IllegalArgumentException::class.java) { readSample("x", wav(0, 1, 100) { i, _ -> i }) }
        assertThrows(IllegalArgumentException::class.java) { readSample("x", wav(4000, 1, 4000 * 31) { i, _ -> i }) }
    }

    @Test fun fileNamesTellTheKey() {
        assertEquals(60, keyFromName("Piano C4"))
        assertEquals(66, keyFromName("Strings_F#4_soft"))
        assertEquals(46, keyFromName("bass Bb2"))
        assertEquals(0, keyFromName("C-1"))
        assertEquals(null, keyFromName("Kick 1"))
        assertEquals(null, keyFromName("Loop 120"))
    }

    @Test fun theFirstImportSharesTheKeyboardOutByRoot() {
        val zones = emptyList<Zone>().plusSamples(listOf(sample("C5"), sample("C3"), sample("C4")))
        val ranges = zones.map { it[ZoneParam.KEY_LOW].toInt()..it[ZoneParam.KEY_HIGH].toInt() }
        assertEquals(listOf(67..127, 0..54, 55..66), ranges)
        val more = zones.plusSamples(listOf(sample("D2")))
        assertEquals(38f, more.last()[ZoneParam.KEY_LOW])
        assertEquals(38f, more.last()[ZoneParam.KEY_HIGH])
        assertEquals(MAX_ZONES, List(50) { sample("x$it") }.let { emptyList<Zone>().plusSamples(it) }.size)
    }

    @Test fun aRecordingUsedTwiceCountsOnce() {
        val s = sample("a")
        val song = Song().addTrack("s", Kind.SAMPLER).addTrack("d", Kind.DRUMS)
            .updateTrack(1) { it.copy(zones = listOf(Zone(s), Zone(s))) }
            .updateTrack(2) { t -> t.copy(kit = t.kit.map { it.copy(sample = s) }) }
        assertEquals(2, song.sampleSize())
    }

    @Test fun aLowAndItsHighStayInOrder() {
        val zone = Zone(sample("a")).with(ZoneParam.LOOP_START, 0.6f).with(ZoneParam.LOOP_END, 0.2f)
        assertEquals(0.2f, zone[ZoneParam.LOOP_START])
        assertEquals(0.8f, zone.with(ZoneParam.KEY_HIGH, 30f).with(ZoneParam.KEY_LOW, 40f).with(ZoneParam.START, 0.8f)[ZoneParam.END] - 0.2f)
    }

    @Test fun zonesPadsEffectsAndTheLimiterAreSavedWithTheProject() {
        val s = Sample("stereo", floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), 2)
        val zone = Zone(s).with(ZoneParam.ROOT, 48f).with(ZoneParam.LOOP_MODE, 2f)
        var song = Song(limiter = -6f).addTrack("s", Kind.SAMPLER).addTrack("d", Kind.DRUMS)
        song = song.updateTrack(1) { it.copy(zones = listOf(zone), fx = it.fx.toMutableList().also { f -> f[0] = 3f }) }
        song = song.updateTrack(2) { t -> t.copy(kit = t.kit.mapIndexed { i, p -> if (i == 9) p.with(PadParam.TUNE, -5f).copy(sample = s) else p }) }
        val store = ProjectStore(folder.root)
        store.save("p", song)
        assertEquals(song, store.load("p"))
    }

    @Test fun aProjectFromBeforeOpensWithBuiltInDrumsAndNoEffects() {
        val old = JSONObject(
            """{"tempo":120,"keyRoot":0,"minor":false,"master":0.8,"tracks":[{"id":1,"name":"d","kind":"DRUMS",
            "volume":0.8,"pan":0,"mute":false,"solo":false,"clips":[]}]}""",
        )
        val song = songFromJson(old)
        assertEquals(Song(tracks = listOf(Track(1, "d", Kind.DRUMS))), song)
    }
}
