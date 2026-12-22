package io.github.taxuslapis.olosun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTest {
    private fun names(root: Int, scale: MusicScale, german: Boolean = false) =
        spell(root, scale.mask).let { s -> (0..11).filter { scale.mask.has(it) }.map { s.name(root + it, german) } }

    @Test fun thereAreTheThirtyFiveScalesOfLive() {
        assertEquals(35, factoryScales.size)
        assertEquals(MusicScale("8-Tone Spanish", maskOf(0, 1, 3, 4, 5, 6, 8, 10)), factoryScales[21])
        assertEquals("Messiaen 3", factoryScales[30].name)
    }

    @Test fun scalesAreSpelledWithOneLetterPerStep() {
        assertEquals(listOf("D", "E", "F#", "G", "A", "B", "C#"), names(2, MAJOR))
        assertEquals(listOf("Db", "Eb", "F", "Gb", "Ab", "Bb", "C"), names(1, MAJOR))
        assertEquals(listOf("Es", "F", "Ges", "As", "B", "Ces", "Des"), names(3, MINOR, german = true))
        assertEquals(listOf("Gis", "Ais", "H", "Cis", "Dis", "E", "Fisis"), names(8, factoryScales[13], german = true))
        assertEquals("C4", spell(0, MAJOR.mask).nameWithOctave(60, german = false))
    }

    @Test fun triadsAndTheirNumerals() {
        val cmaj7 = maskOf(0, 4, 7, 11)
        assertEquals(listOf(Triad(0, false), Triad(4, true)), findTriads(cmaj7))
        assertEquals("iv", romanNumeral(Triad(5, true), 0))
        assertEquals("♭VII", romanNumeral(Triad(10, false), 0))
        assertEquals("a-Moll", chordName(Triad(9, true), spell(0, MAJOR.mask), german = true))
    }

    @Test fun theKeyIsFoundFromTheNotes() {
        val histogram = FloatArray(12).also { h -> listOf(7, 9, 11, 0, 2, 4, 6, 7, 11, 2, 7).forEach { h[it]++ } }
        assertEquals(7 to false, detectKey(histogram))
        assertNull(detectKey(FloatArray(12)))
    }

    @Test fun formulasAsStepsOrDegrees() {
        assertEquals(MAJOR.mask, parseFormula("2-2-1-2-2-2-1"))
        assertEquals(MAJOR.mask, parseFormula("2 2 1 2 2 2"))
        assertEquals(MINOR.mask, parseFormula("0 2 3 5 7 8 10"))
        for (bad in listOf("", "x", "0 12", "13", "6 7", "2 0", "999")) assertNull(bad, parseFormula(bad))
    }

    private val song = Song().addTrack("s", Kind.INSTRUMENT)

    @Test fun recordedNotesMakeAClipAndSnapToTheGrid() {
        val s = song.record(1, listOf(Take(60, BAR + 10, BAR + 50, 0.5f)), SIXTEENTH)
        assertEquals(listOf(Clip(1, BAR, BAR, listOf(Note(0, 40, 60, 0.5f)))), s.tracks[0].clips)
    }

    @Test fun aLaterNoteExtendsTheClipBeforeItAndARepeatReplaces() {
        var s = song.record(1, listOf(Take(60, 0, 24, 0.5f)), 1)
        s = s.record(1, listOf(Take(62, BAR, BAR + 24, 0.5f), Take(60, 0, 48, 0.9f)), 1)
        val clip = s.tracks[0].clips.single()
        assertEquals(2 * BAR, clip.length)
        assertEquals(listOf(Note(0, 48, 60, 0.9f), Note(BAR, 24, 62, 0.5f)), clip.notes.sortedBy { it.start })
    }

    @Test fun recordingNeverOverlapsTheNextClipAndStaysInside() {
        var s = song.addClip(1, 2 * BAR)
        s = s.record(1, listOf(Take(60, BAR + 300, 3 * BAR, 1f)), 1)
        val first = s.tracks[0].clips.first { it.start == BAR }
        assertEquals(BAR, first.length)
        assertEquals(84, first.notes.single().length)
    }

    @Test fun aStartQuantizedOntoTheLoopEndGoesToItsBeginning() {
        val s = song.setLoop(0, BAR).record(1, listOf(Take(60, BAR - 2, BAR, 0.5f)), SIXTEENTH)
        assertEquals(0, s.tracks[0].clips.single().notes.single().start)
        assertEquals(0, s.tracks[0].clips.single().start)
    }

    @Test fun scaleFilesOfThePluginLoad() {
        val scale = scaleFromJson("""{"name":"Mine","notes":[0,3,7]}""")
        assertEquals(MusicScale("Mine", maskOf(0, 3, 7)), scale)
        assertEquals(scale, scaleFromJson(scale.toJson()))
        assertTrue(runCatching { scaleFromJson("""{"name":"x","notes":[12]}""") }.isFailure)
    }

    @Test fun theLatticeHitsNodesEdgesAndTriads() {
        fun pitches(x: Float, y: Float) = latticeHit(x, y).map { it.semitones.mod(12) }.sorted()
        assertEquals(listOf(0), pitches(0.1f, 0.05f))
        assertEquals(listOf(0, 7), pitches(0.5f, 0f)) // the fifth to the right
        assertEquals(listOf(0, 4, 7), pitches(0.5f, 0.3f)) // above it the major triad
        assertEquals(listOf(0, 3, 7), pitches(0.5f, -0.3f)) // below it the minor one
    }

    @Test fun theKeyboardPrefersBlackKeysInTheirUpperPart() {
        assertEquals(1, keyboardHit(1f, 0.3f))
        assertEquals(2, keyboardHit(1.1f, 0.9f))
        assertEquals(4, keyboardHit(2.9f, 0.3f)) // no black key between E and F
        assertEquals(36, keyboardHit(21.5f, 0.3f))
        assertNull(keyboardHit(22f, 0.5f))
    }

    @Test fun theChordPathTakesTheLargestThingThatSounds() {
        assertEquals(listOf(maskOf(0, 4, 7), maskOf(4, 7, 11)), pathEntries(maskOf(0, 4, 7, 11)))
        assertEquals(listOf(maskOf(9, 0)), pathEntries(maskOf(9, 0)))
        assertEquals(listOf(maskOf(0), maskOf(1)), pathEntries(maskOf(0, 1)))
        val c = maskOf(0, 4, 7)
        assertEquals(listOf(Played(c)), listOf(Played(c)).plusSounding(c))
        assertEquals("a-Moll vi", describe(maskOf(9, 0, 4), spell(0, MAJOR.mask), 0, german = true))
        assertEquals("A–C", describe(maskOf(9, 0), spell(0, MAJOR.mask), 0, german = false))
    }

    @Test fun thePathStaysTogetherAndKeepsItsChordsInAnotherKey() {
        val masks = listOf(maskOf(0, 4, 7), maskOf(9, 0, 4), maskOf(5, 9, 0), maskOf(7, 11, 2))
        val path = masks.map { Played(it) }
        for (root in 0..11) {
            val places = layoutPath(path, root)
            assertEquals(masks, places.map { nodes -> nodes.fold(0) { m, n -> m or maskOf((root + n.semitones).mod(12)) } })
        }
    }

    @Test fun aTappedChordStaysWhereItWasTappedUntilTheKeyChanges() {
        val far = listOf(Node(4, -1), Node(5, -1), Node(4, 0))
        val mask = far.fold(0) { m, n -> m or maskOf(n.semitones.mod(12)) }
        val path = emptyList<Played>().plusSounding(mask, far, 0)
        assertEquals(far, layoutPath(path, 0).single())
        assertTrue(layoutPath(path, 7).single() != far)
    }

    @Test fun stepsBecomeAClip() {
        val steps = listOf(Step(listOf(60, 64), PPQ), Step(emptyList(), PPQ), Step(listOf(67), PPQ))
        val s = song.copy(steps = steps).stepsToClip(1, 0)
        assertEquals(Clip(1, 0, BAR, listOf(Note(0, PPQ, 60), Note(0, PPQ, 64), Note(2 * PPQ, PPQ, 67))), s.tracks[0].clips.single())
        assertEquals(BAR, s.stepsToClip(1, 0).tracks[0].clips[1].start) // the place is taken
        assertEquals(steps, songFromJson(s.toJson()).steps)
    }

    @Test fun aPluginTrackSurvivesSavingAndABadIdIsDropped() {
        val ref = PluginRef("p", "0123456789abcdef0123456789abcdef01234567", mapOf(4000000000L to 0.5))
        val s = song.updateTrack(1) { it.copy(kind = Kind.PLUGIN, plugin = ref) }
        assertEquals(ref, songFromJson(s.toJson()).tracks[0].plugin)
        val installed = s.updateTrack(1) { it.copy(plugin = ref.copy(id = "aap:juceaap:os-251")) }
        assertEquals("aap:juceaap:os-251", songFromJson(installed.toJson()).tracks[0].plugin?.id)
        val bad = song.updateTrack(1) { it.copy(plugin = ref.copy(id = "../../x")) }
        assertNull(songFromJson(bad.toJson()).tracks[0].plugin)
    }

    @Test fun midiBytesBecomeNotes() {
        val got = ArrayList<Pair<Int, Int>>()
        val parser = MidiParser { p, v -> got += p to v }
        fun feed(vararg b: Int) = parser.feed(ByteArray(b.size) { b[it].toByte() }, 0, b.size)
        feed(0x90, 60, 100, 62, 90) // running status
        feed(0xf8, 0x80, 60) // a message cut in two, with a clock byte before
        feed(0xf8, 0)
        feed(0x90, 62, 0) // note on with velocity 0 is a release
        feed(0xc0, 5, 0xb0, 1, 64, 0xf0, 1, 2, 0xf7, 60, 60) // program, controller, system exclusive
        assertEquals(listOf(60 to 100, 62 to 90, 60 to 0, 62 to 0), got)
    }
}
