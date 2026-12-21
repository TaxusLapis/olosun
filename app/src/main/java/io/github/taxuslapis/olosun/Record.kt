package io.github.taxuslapis.olosun

/** A note as it was played, at absolute ticks. */
data class Take(val pitch: Int, val start: Int, val end: Int, val velocity: Float)

private const val SHORTEST = SIXTEENTH / 4

private fun Int.toGrid(grid: Int) = if (grid <= 1) this else (this + grid / 2) / grid * grid

/**
 * The song with the played [notes] on a track, their starts moved to the nearest [grid] line (1 = not at all).
 * A note goes into the clip under its start; where there is none, a clip is made that reaches to the
 * bar after the note, without running into the next one.
 */
fun Song.record(trackId: Int, notes: List<Take>, grid: Int): Song = notes.sortedBy { it.start }.fold(this) { song, note ->
    var start = note.start.coerceAtLeast(0).toGrid(grid)
    // moved onto the end of the loop means: at its beginning
    song.loop?.takeIf { it.on && note.start < it.end && start >= it.end }?.let { start = it.start }
    val length = (note.end - note.start).coerceAtLeast(SHORTEST)
    val track = song.track(trackId) ?: return@fold song
    val at = track.clips.firstOrNull { start >= it.start && start < it.end }
    val barStart = start / BAR * BAR
    val needed = (start + length + BAR - 1) / BAR * BAR
    val next = track.clips.filter { it.start > start }.minOfOrNull { it.start }
    val clip = at ?: run {
        // a clip that ends right at this bar grows instead of getting a neighbour
        val before = track.clips.firstOrNull { it.end == barStart }
        val end = minOf(needed, next ?: needed)
        if (before != null) before.copy(length = end - before.start)
        else Clip((track.clips.maxOfOrNull { it.id } ?: 0) + 1, barStart, end - barStart)
    }
    val inside = start - clip.start
    val fitted = Note(inside, length.coerceAtMost(clip.length - inside), note.pitch, note.velocity.coerceIn(0.05f, 1f))
    // the same key struck again on the same spot replaces what was there
    val changed = clip.copy(notes = clip.notes.filterNot { it.pitch == fitted.pitch && it.start == fitted.start } + fitted)
    song.updateTrack(trackId) { t -> t.copy(clips = t.clips.filterNot { it.id == changed.id } + changed) }
}
