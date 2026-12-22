package io.github.taxuslapis.olosun

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SongTest {
    @get:Rule val folder = TemporaryFolder()

    private val song = Song(tracks = listOf(Track(1, "Bass", Kind.INSTRUMENT)))
    private fun Song.clips() = tracks[0].clips
    private fun Song.notes() = clips()[0].notes
    private fun withClip() = song.addClip(1, 10)

    @Test fun newClipSnapsToItsBarAndRefusesOverlap() {
        val one = song.addClip(1, BAR + 7)
        assertEquals(BAR, one.clips().single().start)
        assertEquals(one, one.addClip(1, BAR + 50))
    }

    @Test fun movingAClipSnapsStaysPositiveAndNeverOverlaps() {
        val two = withClip().addClip(1, 2 * BAR)
        val id = two.clips()[1].id
        assertEquals(BAR, two.moveClip(1, id, BAR + 100).clips()[1].start)
        assertEquals(two, two.moveClip(1, id, 10))
        assertEquals(0, song.addClip(1, BAR).let { it.moveClip(1, it.clips()[0].id, -999) }.clips()[0].start)
    }

    @Test fun resizingAClipSnapsToBarsAndStopsAtTheNextClip() {
        val two = withClip().addClip(1, 3 * BAR)
        val id = two.clips()[0].id
        assertEquals(2 * BAR, two.resizeClip(1, id, 2 * BAR + 20).clips()[0].length)
        assertEquals(3 * BAR, two.resizeClip(1, id, 9 * BAR).clips()[0].length)
        assertEquals(BAR, two.resizeClip(1, id, -5).clips()[0].length)
        assertEquals(4 * BAR, two.end())
    }

    @Test fun duplicateGoesDirectlyAfterTheClip() {
        val s = withClip().let { it.duplicateClip(1, it.clips()[0].id) }
        assertEquals(listOf(0, BAR), s.clips().map { it.start })
        assertEquals(2, s.clips().map { it.id }.toSet().size)
    }

    @Test fun tappingAddsASixteenthAndTappingItAgainRemovesIt() {
        val clip = withClip().clips()[0].id
        val added = withClip().toggleNote(1, clip, SIXTEENTH + 5, 60)
        assertEquals(Note(SIXTEENTH, SIXTEENTH, 60), added.notes().single())
        assertEquals(emptyList<Note>(), added.toggleNote(1, clip, SIXTEENTH + 1, 60).notes())
    }

    @Test fun aChangedNoteIsKeptInsideItsClipAndRange() {
        val base = withClip()
        val clip = base.clips()[0].id
        val one = base.toggleNote(1, clip, 0, 60)
        val changed = one.changeNote(1, clip, one.notes()[0], Note(BAR * 2, BAR * 2, 200, 7f))
        assertEquals(Note(BAR - SIXTEENTH, SIXTEENTH, 127, 1f), changed.notes().single())
    }

    @Test fun eventsAreSortedWithReleaseBeforeAttackOnTheSameTick() {
        val base = song.addClip(1, BAR)
        val clip = base.clips()[0].id
        val s = base.toggleNote(1, clip, SIXTEENTH, 60).toggleNote(1, clip, 0, 60)
        assertEquals(
            listOf(
                Event(BAR, 60, 0.8f), Event(BAR + SIXTEENTH, 60, 0f),
                Event(BAR + SIXTEENTH, 60, 0.8f), Event(BAR + 2 * SIXTEENTH, 60, 0f),
            ),
            s.tracks[0].events(),
        )
    }

    @Test fun soloSilencesTheOthersAndMuteWins() {
        val a = Track(1, "a", Kind.INSTRUMENT, volume = 0.5f)
        val b = Track(2, "b", Kind.INSTRUMENT, solo = true, pan = -1f)
        val s = Song(tracks = listOf(a, b), master = 1f)
        assertEquals(0f to 0f, s.gain(a))
        assertEquals(b.volume to 0f, s.gain(b))
        assertEquals(0f to 0f, s.gain(b.copy(mute = true)))
    }

    @Test fun undoAndRedo() {
        val history = History(song)
        history.edit { it.copy(tempo = 90) }
        history.edit { it }  // no change, no undo step
        history.undo()
        assertEquals(120, history.song.tempo)
        history.redo()
        assertEquals(90, history.song.tempo)
        history.undo()
        history.undo()
        assertEquals(120, history.song.tempo)
    }

    @Test fun savedSongLoadsUnchanged() {
        val base = withClip()
        val s = base.toggleNote(1, base.clips()[0].id, 0, 64).copy(tempo = 96, keyRoot = 7, scale = factoryScales[13])
        val store = ProjectStore(folder.root)
        store.save("Erste Idee", s)
        assertEquals(listOf("Erste Idee"), store.names())
        assertEquals(s, store.load("Erste Idee"))
        assertEquals(true, store.delete("Erste Idee"))
        assertEquals(emptyList<String>(), store.names())
    }

    @Test fun aPluginStateBelongsToItsProjectTrackAndPlugin() {
        val store = ProjectStore(folder.root)
        store.save("a", song)
        val state = byteArrayOf(0, 10, -1, 10)
        store.saveState("a", 4, "aap:x", byteArrayOf(1))
        store.saveState("a", 4, "aap:x", state)
        assertEquals(state.toList(), store.loadState("a", 4, "aap:x")?.toList())
        assertNull(store.loadState("a", 4, "aap:xy"))
        assertNull(store.loadState("a", 5, "aap:x"))
        assertNull(store.loadState("b", 4, "aap:x"))
        assertEquals(listOf("a"), store.names())
        store.dropState("a", 4)
        assertNull(store.loadState("a", 4, "aap:x"))
        store.saveState("a", 4, "aap:x", state)
        store.delete("a")
        assertNull(store.loadState("a", 4, "aap:x"))
    }

    @Test fun brokenFileIsReportedAndBadNamesStayInTheFolder() {
        val store = ProjectStore(folder.root)
        folder.newFile("kaputt.json").writeText("{")
        assertThrows(Exception::class.java) { store.load("kaputt") }
        assertNull(ProjectStore.cleanName(" ../ "))
        assertEquals("a b", ProjectStore.cleanName("a/ b"))
    }

    @Test fun aLoopSnapsToWholeBarsAndKeepsAtLeastOne() {
        assertEquals(Loop(0, 2 * BAR), Song().setLoop(100, 500).loop)
        assertEquals(Loop(BAR, 2 * BAR), Song().setLoop(400, 400).loop)
        assertEquals(Loop(BAR, 3 * BAR), Song().setLoop(3 * BAR - 1, BAR + 1).loop) // dragged backwards
        assertEquals(Loop(0, BAR), Song().setLoop(-500, -10).loop)
    }

    @Test fun theLoopIsSavedAndBrokenOnesAreDropped() {
        val song = Song().setLoop(0, 4 * BAR).copy(loop = Loop(0, 4 * BAR, on = false))
        assertEquals(song.loop, songFromJson(song.toJson()).loop)
        assertNull(songFromJson(Song().toJson()).loop)
        val broken = Song().toJson().put("loop", JSONObject().put("start", 500).put("end", 100).put("on", true))
        assertNull(songFromJson(broken).loop)
    }

    @Test fun aLostTrackHandsTheSelectionToItsNeighbour() {
        val one = Song().copy(tracks = emptyList()).addTrack("a", Kind.INSTRUMENT)
        val three = one.addTrack("b", Kind.DRUMS).addTrack("c", Kind.INSTRUMENT)
        val (a, b, c) = three.tracks.map { it.id }
        assertEquals(b, three.selected(b, one)?.id)
        assertEquals(a, one.selected(c, three)?.id)
        assertEquals(c, three.copy(tracks = three.tracks.filter { it.id != b }).selected(b, three)?.id)
        assertEquals(null, one.copy(tracks = emptyList()).selected(a, one))
    }
}
