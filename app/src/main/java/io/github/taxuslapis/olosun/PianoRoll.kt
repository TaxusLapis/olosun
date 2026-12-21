package io.github.taxuslapis.olosun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

private val rowHeight = 48.dp

/** General MIDI drum keys, top row first; same order as R.array.drum_names. */
val drumKeys = listOf(49, 51, 50, 46, 47, 45, 42, 39, 38, 36)
private val melodicKeys = (127 downTo 0).toList()

/** A note being dragged: what it was, and what it will become on release. */
private data class NoteDrag(val from: Note, val to: Note, val resize: Boolean)

@Composable
fun PianoRoll(daw: Daw, modifier: Modifier = Modifier) {
    val track = daw.song.track(daw.trackId)
    val clip = daw.song.clip(daw.trackId, daw.clipId)
    if (track == null || clip == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.no_clip), Modifier.padding(24.dp),
                color = Dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
        }
        return
    }
    // scroll and zoom start over for another clip
    androidx.compose.runtime.key(track.id, clip.id) { Grid(daw, track, clip, modifier) }
}

@Composable
private fun Grid(daw: Daw, track: Track, clip: Clip, modifier: Modifier) {
    val density = LocalDensity.current
    val row = with(density) { rowHeight.toPx() }
    val grip = with(density) { 24.dp.toPx() }
    val drums = track.kind == Kind.DRUMS
    val keys = if (drums) drumKeys else melodicKeys
    val noteNames = stringArrayResource(R.array.note_names)
    val drumNames = stringArrayResource(R.array.drum_names)

    var widen by remember { mutableFloatStateOf(1f) } // 1 = the whole clip fits
    var scrollX by remember { mutableFloatStateOf(0f) }
    var scrollY by remember { mutableFloatStateOf(Float.NaN) } // NaN until the first layout
    var view by remember { mutableStateOf(IntSize.Zero) }
    var drag by remember { mutableStateOf<NoteDrag?>(null) }
    var scrollFrom by remember { mutableStateOf(Offset.Zero) }
    var stroked by remember { mutableStateOf<Note?>(null) } // velocity being drawn

    val perTick = view.width * widen / clip.length
    val maxX = (view.width * widen - view.width).coerceAtLeast(0f)
    val maxY = (keys.size * row - view.height).coerceAtLeast(0f)
    // first view: the clip's notes, or the octave around middle C. Fixed on opening, so rows stay put while editing.
    val middle = remember { clip.notes.map { it.pitch }.average().let { if (it.isNaN()) 64.0 else it } }
    val firstY = if (drums) maxY else ((127 - middle).toFloat() * row - view.height / 2f)
    val shownY = (if (scrollY.isNaN()) firstY else scrollY).coerceIn(0f, maxY)
    val shownX = scrollX.coerceIn(0f, maxX)

    fun tickAt(x: Float) = if (perTick > 0) ((x + shownX) / perTick).toInt() else 0
    fun pitchAt(y: Float) = keys.getOrNull(((y + shownY) / row).toInt())
    fun noteAt(at: Offset): Note? {
        val pitch = pitchAt(at.y) ?: return null
        return clip.notes.firstOrNull { it.pitch == pitch && tickAt(at.x) in it }
    }

    val grid = object : Touch() {
        override fun tap(at: Offset) {
            val pitch = pitchAt(at.y) ?: return
            if (noteAt(at) == null) daw.preview(pitch)
            val tick = tickAt(at.x)
            daw.edit { it.toggleNote(track.id, clip.id, tick, pitch) }
        }

        override fun dragStart(at: Offset) {
            scrollFrom = Offset(shownX, shownY)
            drag = noteAt(at)?.let {
                val right = (it.start + it.length) * perTick - shownX
                NoteDrag(it, it, right - at.x < minOf(grip, it.length * perTick * 0.4f))
            }
        }

        override fun drag(total: Offset) {
            val active = drag
            if (active == null) {
                scrollX = (scrollFrom.x - total.x).coerceIn(0f, maxX)
                scrollY = (scrollFrom.y - total.y).coerceIn(0f, maxY)
                return
            }
            val from = active.from
            val ticks = (total.x / perTick / SIXTEENTH).roundToInt() * SIXTEENTH
            drag = if (active.resize) {
                val length = (from.length + ticks).coerceIn(SIXTEENTH, clip.length - from.start)
                active.copy(to = from.copy(length = length))
            } else {
                val index = (keys.indexOf(from.pitch) + (total.y / row).roundToInt()).coerceIn(0, keys.lastIndex)
                val start = (from.start + ticks).coerceIn(0, clip.length - SIXTEENTH)
                if (keys[index] != active.to.pitch) daw.preview(keys[index])
                active.copy(to = from.copy(start = start, pitch = keys[index]))
            }
        }

        override fun dragEnd() {
            drag?.let { d -> daw.edit { it.changeNote(track.id, clip.id, d.from, d.to) } }
            drag = null
        }

        override fun transform(centre: Offset, pan: Offset, zoom: Float) {
            val anchor = (centre.x + shownX) / (view.width * widen)
            widen = (widen * zoom).coerceIn(1f, 8f)
            scrollX = (anchor * view.width * widen - centre.x - pan.x).coerceIn(0f, view.width * (widen - 1))
            scrollY = (shownY - pan.y).coerceIn(0f, maxY)
        }
    }

    fun level(y: Float, height: Float) = (1f - y / height).coerceIn(0.05f, 1f)
    fun startingNear(x: Float) = clip.notes.minByOrNull { abs(it.start * perTick - shownX - x) }
        ?.takeIf { abs(it.start * perTick - shownX - x) < grip * 1.5f }
    var laneHeight by remember { mutableFloatStateOf(1f) }
    var strokeFrom by remember { mutableStateOf(Offset.Zero) }
    var original by remember { mutableStateOf<Note?>(null) }
    val lane = object : Touch() {
        private fun commit() {
            val from = original
            val to = stroked
            if (from != null && to != null) daw.edit { it.changeNote(track.id, clip.id, from, to) }
            original = null
            stroked = null
        }

        private fun start(at: Offset) {
            original = startingNear(at.x)
            stroked = original?.copy(velocity = level(at.y, laneHeight))
            strokeFrom = at
        }

        override fun tap(at: Offset) { start(at); commit() }
        override fun dragStart(at: Offset) = start(at)
        override fun drag(total: Offset) {
            stroked = stroked?.copy(velocity = level(strokeFrom.y + total.y, laneHeight))
        }
        override fun dragEnd() = commit()
    }

    val sidebar = object : Touch() {
        override fun tap(at: Offset) { pitchAt(at.y)?.let { daw.preview(it) } }
        override fun dragStart(at: Offset) { scrollFrom = Offset(shownX, shownY) }
        override fun drag(total: Offset) { scrollY = (scrollFrom.y - total.y).coerceIn(0f, maxY) }
    }

    val measurer = rememberTextMeasurer()
    val small = MaterialTheme.typography.labelMedium
    fun inKey(pitch: Int) = daw.song.scale.mask.has(pitch - daw.song.keyRoot)
    val spelling = spell(daw.song.keyRoot, daw.song.scale.mask)
    val german = noteNames.last() == "H"
    fun name(pitch: Int) =
        if (drums) drumNames[drumKeys.indexOf(pitch)] else spelling.nameWithOctave(pitch, german)

    val color = trackColor(track.id)
    val notes = clip.notes.map { n -> drag?.takeIf { it.from == n }?.to ?: stroked?.takeIf { original == n } ?: n }
    val gridLabel = stringResource(R.string.piano_roll)
    val laneLabel = stringResource(R.string.velocity)
    val keyWidth = if (drums) 120.dp else 56.dp

    Column(modifier) {
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Canvas(Modifier.width(keyWidth).fillMaxHeight().background(Bar).clipToBounds().touch(sidebar)) {
                keys.forEachIndexed { i, pitch ->
                    val y = i * row - shownY
                    if (y > size.height || y + row < 0) return@forEachIndexed
                    if (!drums && inKey(pitch)) drawRect(RowLight, Offset(0f, y), Size(size.width, row))
                    drawLine(Line, Offset(0f, y + row), Offset(size.width, y + row))
                    val root = !drums && pitch % 12 == daw.song.keyRoot
                    val text = measurer.measure(name(pitch), small.copy(color = if (root || drums) Ink else Dim))
                    drawText(text, topLeft = Offset(8.dp.toPx(), y + (row - text.size.height) / 2))
                }
            }
            Canvas(
                Modifier.weight(1f).fillMaxHeight().clipToBounds().onSizeChanged { view = it }.touch(grid)
                    .semantics { contentDescription = gridLabel },
            ) {
                keys.forEachIndexed { i, pitch ->
                    val y = i * row - shownY
                    if (y > size.height || y + row < 0) return@forEachIndexed
                    if (!drums && inKey(pitch)) drawRect(RowLight, Offset(0f, y), Size(size.width, row))
                    drawLine(Faint, Offset(0f, y + row), Offset(size.width, y + row))
                }
                var tick = 0
                while (tick <= clip.length) {
                    val x = tick * perTick - shownX
                    val strong = if (tick % BAR == 0) Dim else if (tick % PPQ == 0) Line else Faint
                    drawLine(strong, Offset(x, 0f), Offset(x, size.height))
                    tick += SIXTEENTH
                }
                for (note in notes) {
                    val index = keys.indexOf(note.pitch)
                    if (index < 0) continue
                    val x = note.start * perTick - shownX
                    val y = index * row - shownY + 3.dp.toPx()
                    val box = Size((note.length * perTick - 2.dp.toPx()).coerceAtLeast(4.dp.toPx()), row - 6.dp.toPx())
                    drawRect(color.copy(alpha = 0.35f + 0.5f * note.velocity), Offset(x, y), box)
                    drawRect(color, Offset(x, y), Size(box.width, 4.dp.toPx()))
                }
                // recorded on this round, not yet in the clip
                for ((id, take) in daw.takes) {
                    val index = keys.indexOf(take.pitch)
                    if (id != track.id || index < 0 || take.start < clip.start || take.start >= clip.end) continue
                    val x = (take.start - clip.start) * perTick - shownX
                    val box = Size((take.end - take.start) * perTick, row - 6.dp.toPx())
                    drawRect(Accent.copy(alpha = 0.6f), Offset(x, index * row - shownY + 3.dp.toPx()), box)
                }
                val head = (daw.position - clip.start) * perTick - shownX
                if (daw.position in clip.start until clip.end) {
                    drawLine(Accent, Offset(head, 0f), Offset(head, size.height), strokeWidth = 2.dp.toPx())
                }
            }
        }
        // next to the play area the notes need the height more
        Row(Modifier.fillMaxWidth().height(if (daw.playPanel) 40.dp else 80.dp).background(Bar)) {
            Box(Modifier.width(keyWidth).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                Text(laneLabel, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, color = Dim)
            }
            // Strength reads as a wedge: tall where the note starts, running out where it ends.
            Canvas(
                Modifier.weight(1f).fillMaxHeight().clipToBounds()
                    .onSizeChanged { laneHeight = it.height.toFloat().coerceAtLeast(1f) }.touch(lane)
                    .semantics { contentDescription = laneLabel },
            ) {
                for (note in notes) {
                    val x = note.start * perTick - shownX
                    val top = size.height * (1f - note.velocity)
                    val wedge = Path().apply {
                        moveTo(x, size.height)
                        lineTo(x, top)
                        lineTo(x + (note.length * perTick).coerceAtLeast(6.dp.toPx()), size.height)
                        close()
                    }
                    drawPath(wedge, color.copy(alpha = 0.4f))
                    drawRect(color, Offset(x, top), Size(3.dp.toPx(), size.height - top))
                }
            }
        }
    }
}
