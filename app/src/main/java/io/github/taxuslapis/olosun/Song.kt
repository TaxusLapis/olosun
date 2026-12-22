package io.github.taxuslapis.olosun

/** Time is counted in ticks. 4/4 only. */
const val PPQ = 96
const val BAR = PPQ * 4
const val SIXTEENTH = PPQ / 4
const val MAX_TRACKS = 8 // the engine creates this many synth instances up front

/** [start] is relative to the clip. */
data class Note(val start: Int, val length: Int, val pitch: Int, val velocity: Float = 0.8f) {
    operator fun contains(tick: Int) = tick >= start && tick < start + length
}

data class Clip(val id: Int, val start: Int, val length: Int = BAR, val notes: List<Note> = emptyList()) {
    val end get() = start + length
}

enum class Kind { INSTRUMENT, DRUMS, SAMPLER, PLUGIN }

data class Track(
    val id: Int,
    val name: String,
    val kind: Kind,
    val volume: Float = 0.8f,
    val pan: Float = 0f,
    val mute: Boolean = false,
    val solo: Boolean = false,
    val clips: List<Clip> = emptyList(),
    val sound: Sound = Sound(), // of the synth; a sampler uses it for filters, envelopes and modulation
    val kit: List<Pad> = List(PADS) { Pad() }, // of a drum track
    val zones: List<Zone> = emptyList(), // of a sampler track
    val fx: List<Float> = FxParam.entries.map { it.preset },
    val plugin: PluginRef? = null,
)

/** A note on ([velocity] > 0) or off at an absolute [tick]. */
data class Event(val tick: Int, val pitch: Int, val velocity: Float)

/** A range of whole bars that repeats while playing; [end] is after the last bar. */
data class Loop(val start: Int, val end: Int, val on: Boolean = true)

/** A step of the sequencer; no notes is a rest. */
data class Step(val notes: List<Int>, val length: Int = SIXTEENTH)

const val MAX_STEPS = 32

data class Song(
    val tempo: Int = 120,
    val keyRoot: Int = 0,
    val scale: MusicScale = MAJOR,
    val master: Float = 0.8f,
    val tracks: List<Track> = emptyList(),
    val loop: Loop? = null,
    val steps: List<Step> = emptyList(),
    val limiter: Float = FxParam.CEILING, // of the sum of all tracks, in dB
)

fun Song.track(id: Int) = tracks.firstOrNull { it.id == id }
/** The track to select once [before] became this song: the same one, or if it is gone the one now in its place. */
fun Song.selected(trackId: Int, before: Song): Track? = track(trackId)
    ?: tracks.getOrNull(before.tracks.indexOfFirst { it.id == trackId }.coerceAtMost(tracks.lastIndex).coerceAtLeast(0))

fun Song.clip(trackId: Int, clipId: Int) = track(trackId)?.clips?.firstOrNull { it.id == clipId }

fun Song.updateTrack(id: Int, change: (Track) -> Track) =
    copy(tracks = tracks.map { if (it.id == id) change(it) else it })

fun Song.addTrack(name: String, kind: Kind) =
    if (tracks.size >= MAX_TRACKS) this
    else {
        val sound = if (kind == Kind.SAMPLER) samplerSound() else Sound()
        copy(tracks = tracks + Track((tracks.maxOfOrNull { it.id } ?: 0) + 1, name, kind, sound = sound))
    }

/** Dragged from [from] to [to], in either direction: snapped outwards to whole bars, at least one. */
fun Song.setLoop(from: Int, to: Int): Song {
    val low = minOf(from, to).coerceAtLeast(0) / BAR * BAR
    val high = (maxOf(from, to).coerceAtLeast(0) + BAR - 1) / BAR * BAR
    return copy(loop = Loop(low, maxOf(high, low + BAR)))
}

fun Song.removeTrack(id: Int) = copy(tracks = tracks.filterNot { it.id == id })

private fun Track.isFree(start: Int, length: Int, ignore: Int = -1) =
    clips.none { it.id != ignore && start < it.end && it.start < start + length }

private fun Track.nextClipId() = (clips.maxOfOrNull { it.id } ?: 0) + 1

private fun snapDown(tick: Int, grid: Int) = tick.coerceAtLeast(0) / grid * grid

fun Song.addClip(trackId: Int, tick: Int) = updateTrack(trackId) { t ->
    val start = snapDown(tick, BAR)
    if (t.isFree(start, BAR)) t.copy(clips = t.clips + Clip(t.nextClipId(), start)) else t
}

/** Moves to the nearest bar; stays put if that would overlap. */
fun Song.moveClip(trackId: Int, clipId: Int, start: Int) = updateTrack(trackId) { t ->
    val clip = t.clips.firstOrNull { it.id == clipId } ?: return@updateTrack t
    val to = (start.coerceAtLeast(0) + BAR / 2) / BAR * BAR
    if (!t.isFree(to, clip.length, clipId)) t
    else t.copy(clips = t.clips.map { if (it.id == clipId) it.copy(start = to) else it })
}

fun Song.duplicateClip(trackId: Int, clipId: Int) = updateTrack(trackId) { t ->
    val clip = t.clips.firstOrNull { it.id == clipId } ?: return@updateTrack t
    if (!t.isFree(clip.end, clip.length)) t
    else t.copy(clips = t.clips + clip.copy(id = t.nextClipId(), start = clip.end))
}

fun Song.removeClip(trackId: Int, clipId: Int) =
    updateTrack(trackId) { t -> t.copy(clips = t.clips.filterNot { it.id == clipId }) }

private fun Song.updateNotes(trackId: Int, clipId: Int, change: (Clip) -> List<Note>) = updateTrack(trackId) { t ->
    t.copy(clips = t.clips.map { if (it.id == clipId) it.copy(notes = change(it)) else it })
}

/** Removes the note under [tick] on [pitch], or adds a sixteenth there. */
fun Song.toggleNote(trackId: Int, clipId: Int, tick: Int, pitch: Int) = updateNotes(trackId, clipId) { clip ->
    val hit = clip.notes.firstOrNull { it.pitch == pitch && tick in it }
    when {
        hit != null -> clip.notes - hit
        tick < 0 || tick >= clip.length || pitch !in 0..127 -> clip.notes
        else -> clip.notes + Note(snapDown(tick, SIXTEENTH), SIXTEENTH, pitch)
    }
}

/** [note] replaced by [to], kept inside the clip and the MIDI ranges. */
fun Song.changeNote(trackId: Int, clipId: Int, note: Note, to: Note) = updateNotes(trackId, clipId) { clip ->
    val start = to.start.coerceIn(0, clip.length - SIXTEENTH)
    val fitted = Note(
        start,
        to.length.coerceIn(SIXTEENTH, clip.length - start),
        to.pitch.coerceIn(0, 127),
        to.velocity.coerceIn(0.05f, 1f),
    )
    clip.notes.map { if (it == note) fitted else it }
}

/** Everything the engine has to play on this track, releases before attacks on the same tick. */
fun Track.events(): List<Event> = clips.flatMap { clip ->
    clip.notes.filter { it.start < clip.length }.flatMap {
        val on = clip.start + it.start
        val off = clip.start + minOf(it.start + it.length, clip.length)
        listOf(Event(on, it.pitch, it.velocity), Event(off, it.pitch, 0f))
    }
}.sortedWith(compareBy<Event> { it.tick }.thenBy { it.velocity > 0f })

/** Left and right gain of a track including solo, mute, pan and master. */
fun Song.gain(track: Track): Pair<Float, Float> {
    if (track.mute || (!track.solo && tracks.any { it.solo })) return 0f to 0f
    val level = track.volume * master
    return level * (1f - track.pan).coerceIn(0f, 1f) to level * (1f + track.pan).coerceIn(0f, 1f)
}

/** Whole bars, at least one, never into the next clip. */
fun Song.resizeClip(trackId: Int, clipId: Int, length: Int) = updateTrack(trackId) { t ->
    val clip = t.clips.firstOrNull { it.id == clipId } ?: return@updateTrack t
    val next = t.clips.filter { it.start > clip.start }.minOfOrNull { it.start }
    val bars = ((length + BAR / 2) / BAR).coerceAtLeast(1) * BAR
    val fitted = if (next == null) bars else minOf(bars, next - clip.start)
    t.copy(clips = t.clips.map { if (it.id == clipId) it.copy(length = fitted) else it })
}

/** The tick after the last clip. */
fun Song.end() = tracks.maxOfOrNull { t -> t.clips.maxOfOrNull { it.end } ?: 0 } ?: 0

/** Writes the steps into a new clip on a track, at the bar of [tick] or, where that is taken, after the last clip. */
fun Song.stepsToClip(trackId: Int, tick: Int): Song {
    val track = track(trackId) ?: return this
    val total = steps.sumOf { it.length }
    if (steps.all { it.notes.isEmpty() }) return this
    val length = (total + BAR - 1) / BAR * BAR
    var start = tick.coerceAtLeast(0) / BAR * BAR
    if (track.clips.any { start < it.end && it.start < start + length }) start = (track.clips.maxOf { it.end } + BAR - 1) / BAR * BAR
    var at = 0
    val notes = steps.flatMap { step -> step.notes.map { Note(at, step.length, it) }.also { at += step.length } }
    val clip = Clip((track.clips.maxOfOrNull { it.id } ?: 0) + 1, start, length, notes)
    return updateTrack(trackId) { it.copy(clips = it.clips + clip) }
}
