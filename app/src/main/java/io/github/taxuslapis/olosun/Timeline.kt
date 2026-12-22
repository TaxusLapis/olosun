package io.github.taxuslapis.olosun

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val rowHeight = 80.dp
private val rulerHeight = 32.dp
private val headWidth = 168.dp
private val resizeZone = 28.dp

/** A clip being dragged: what it was, and what it will become on release. */
private data class ClipDrag(val trackId: Int, val clip: Clip, val resize: Boolean, val start: Int, val length: Int)

@Composable
fun Timeline(daw: Daw, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val row = with(density) { rowHeight.toPx() }
    val ruler = with(density) { rulerHeight.toPx() }
    val grip = with(density) { resizeZone.toPx() }

    var barWidth by remember { mutableFloatStateOf(with(density) { 144.dp.toPx() }) }
    var scrollX by remember { mutableFloatStateOf(0f) }
    var scrollY by remember { mutableFloatStateOf(0f) }
    var view by remember { mutableStateOf(IntSize.Zero) }
    var drag by remember { mutableStateOf<ClipDrag?>(null) }
    var loopFrom by remember { mutableStateOf<Int?>(null) } // set while a finger draws a loop in the ruler
    var loopTo by remember { mutableStateOf(0) }
    var scrollFrom by remember { mutableStateOf(Offset.Zero) }
    var menu by remember { mutableStateOf<Triple<Int, Int, Offset>?>(null) } // track, clip, where

    val song = daw.song
    val perTick = barWidth / BAR
    val maxX = { (maxOf(song.end() + 8 * BAR, 16 * BAR) * perTick - view.width).coerceAtLeast(0f) }
    // one extra row for the "add track" button under the last track
    val maxY = (row * (song.tracks.size + 1) - (view.height - ruler)).coerceAtLeast(0f)
    val shownY = scrollY.coerceIn(0f, maxY)

    fun tickAt(x: Float) = ((x + scrollX) / perTick).toInt()
    fun trackAt(y: Float) = if (y < ruler) null else song.tracks.getOrNull(((y - ruler + shownY) / row).toInt())
    fun clipAt(at: Offset): Pair<Track, Clip>? {
        val track = trackAt(at.y) ?: return null
        val tick = tickAt(at.x)
        return track.clips.firstOrNull { tick >= it.start && tick < it.end }?.let { track to it }
    }

    fun open(trackId: Int, clipId: Int) {
        daw.trackId = trackId
        daw.clipId = clipId
    }

    val touch = object : Touch() {
        override fun tap(at: Offset) {
            if (at.y < ruler) return daw.setStart(tickAt(at.x))
            val hit = clipAt(at)
            if (hit != null) open(hit.first.id, hit.second.id) else trackAt(at.y)?.let { daw.trackId = it.id }
        }

        override fun doubleTap(at: Offset) {
            val track = trackAt(at.y) ?: return
            if (clipAt(at) != null) return
            val tick = tickAt(at.x)
            daw.edit { it.addClip(track.id, tick) }
            daw.song.track(track.id)?.clips?.firstOrNull { tick >= it.start && tick < it.end }
                ?.let { open(track.id, it.id) }
        }

        override fun longPress(at: Offset) {
            clipAt(at)?.let { (track, clip) ->
                open(track.id, clip.id)
                menu = Triple(track.id, clip.id, at)
            }
        }

        override fun dragStart(at: Offset) {
            loopFrom = if (at.y < ruler) tickAt(at.x) else null
            loopTo = loopFrom ?: 0
            scrollFrom = Offset(scrollX, shownY)
            drag = clipAt(at)?.let { (track, clip) ->
                val right = clip.end * perTick - scrollX
                // a narrow clip keeps most of its width for moving
                val resize = right - at.x < minOf(grip, clip.length * perTick / 3)
                ClipDrag(track.id, clip, resize, clip.start, clip.length)
            }
        }

        override fun drag(total: Offset) {
            val active = drag
            loopFrom?.let { loopTo = it + (total.x / perTick).roundToInt(); return }
            if (active == null) {
                scrollX = (scrollFrom.x - total.x).coerceIn(0f, maxX())
                scrollY = (scrollFrom.y - total.y).coerceIn(0f, maxY)
                return
            }
            val delta = (total.x / perTick).roundToInt()
            drag = if (active.resize) {
                active.copy(length = (active.clip.length + delta).coerceAtLeast(BAR))
            } else {
                active.copy(start = (active.clip.start + delta).coerceAtLeast(0))
            }
        }

        override fun dragEnd() {
            loopFrom?.let { from -> daw.edit { it.setLoop(from, loopTo) } }
            loopFrom = null
            drag?.let { d ->
                daw.edit {
                    if (d.resize) it.resizeClip(d.trackId, d.clip.id, d.length)
                    else it.moveClip(d.trackId, d.clip.id, d.start)
                }
            }
            drag = null
        }

        override fun transform(centre: Offset, pan: Offset, zoom: Float) {
            val anchor = (centre.x + scrollX) / barWidth
            barWidth = (barWidth * zoom).coerceIn(with(density) { 32.dp.toPx() }, with(density) { 480.dp.toPx() })
            scrollX = (anchor * barWidth - centre.x - pan.x).coerceIn(0f, maxX())
            scrollY = (shownY - pan.y).coerceIn(0f, maxY)
        }
    }

    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelMedium.copy(color = Dim)
    val description = stringResource(R.string.timeline)

    Row(modifier) {
        Column(Modifier.width(headWidth).fillMaxHeight().background(Bar)) {
            Spacer(Modifier.height(rulerHeight))
            Box(Modifier.fillMaxSize().clipToBounds()) {
                Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).offset(y = with(density) { -shownY.toDp() })) {
                    song.tracks.forEach { TrackHead(daw, it) }
                    AddTrack(daw)
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            Canvas(
                Modifier.fillMaxSize().clipToBounds().onSizeChanged { view = it }.touch(touch)
                    .semantics { contentDescription = description },
            ) {
                val beat = barWidth / 4
                // rows and beat grid
                clipRect(top = ruler) {
                    song.tracks.forEachIndexed { i, _ ->
                        val y = ruler + (i + 1) * row - shownY
                        drawLine(Line, Offset(0f, y), Offset(size.width, y))
                    }
                }
                // the loop: a band in the ruler, edges and a faint tint over the lanes
                val shownLoop = loopFrom?.let { Song().setLoop(it, loopTo).loop } ?: song.loop
                shownLoop?.let { loop ->
                    val x0 = loop.start * perTick - scrollX
                    val x1 = loop.end * perTick - scrollX
                    val on = loop.on || loopFrom != null
                    drawRect(Ink.copy(alpha = if (on) 0.25f else 0.1f), Offset(x0, 0f), Size(x1 - x0, ruler))
                    if (on) drawRect(Ink.copy(alpha = 0.05f), Offset(x0, ruler), Size(x1 - x0, size.height - ruler))
                    for (x in listOf(x0, x1)) drawLine(Dim, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                }
                var index = (scrollX / beat).toInt()
                while (index * beat - scrollX < size.width) {
                    val x = index * beat - scrollX
                    val bar = index % 4 == 0
                    if (bar || beat > 24.dp.toPx()) {
                        drawLine(if (bar) Line else Faint, Offset(x, if (bar) 0f else ruler), Offset(x, size.height))
                    }
                    // skip numbers that would collide when zoomed out
                    val step = if (barWidth < 56.dp.toPx()) 4 else 1
                    if (bar && index / 4 % step == 0) {
                        val number = measurer.measure("${index / 4 + 1}", label)
                        drawText(number, topLeft = Offset(x + 6.dp.toPx(), (ruler - number.size.height) / 2))
                    }
                    index++
                }
                clipRect(top = ruler) {
                    song.tracks.forEachIndexed { i, track ->
                        for (original in track.clips) {
                            val moving = drag?.takeIf { it.trackId == track.id && it.clip.id == original.id }
                            val clip = moving?.let { original.copy(start = it.start, length = it.length) } ?: original
                            val x = clip.start * perTick - scrollX
                            val y = ruler + i * row - shownY + 4.dp.toPx()
                            val box = Size(clip.length * perTick - 2.dp.toPx(), row - 8.dp.toPx())
                            val color = trackColor(track.id)
                            val selected = daw.trackId == track.id && daw.clipId == clip.id
                            drawRect(color.copy(alpha = if (track.mute) 0.12f else 0.28f), Offset(x, y), box)
                            drawRect(color, Offset(x, y), Size(box.width, 5.dp.toPx()))
                            if (selected) drawRect(Ink, Offset(x, y), box, style = Stroke(2.dp.toPx()))
                            if (clip.notes.isEmpty()) continue
                            val low = clip.notes.minOf { it.pitch }
                            val span = (clip.notes.maxOf { it.pitch } - low).coerceAtLeast(11)
                            val inner = box.height - 20.dp.toPx()
                            for (note in clip.notes) {
                                if (note.start >= clip.length) continue
                                val nx = x + note.start * perTick
                                val ny = y + 10.dp.toPx() + inner * (1f - (note.pitch - low).toFloat() / span)
                                val width = minOf(note.length, clip.length - note.start) * perTick - 1.dp.toPx()
                                drawRect(color, Offset(nx, ny), Size(width.coerceAtLeast(2.dp.toPx()), 5.dp.toPx()))
                            }
                        }
                    }
                }
                // where playback starts, and the playhead
                val from = daw.startTick * perTick - scrollX
                drawRect(Ink, Offset(from - 1.dp.toPx(), 0f), Size(2.dp.toPx(), ruler))
                val head = daw.position * perTick - scrollX
                drawLine(Accent, Offset(head, 0f), Offset(head, size.height), strokeWidth = 2.dp.toPx())
                drawLine(Line, Offset(0f, ruler), Offset(size.width, ruler))
            }
            menu?.let { (trackId, clipId, at) ->
                // anchored by an empty box at the finger
                Box(Modifier.offset(x = with(density) { at.x.toDp() }, y = with(density) { at.y.toDp() }).size(1.dp)) {
                    DropdownMenu(expanded = true, onDismissRequest = { menu = null }, offset = DpOffset(0.dp, 0.dp)) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.duplicate)) },
                            onClick = { daw.edit { it.duplicateClip(trackId, clipId) }; menu = null },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete)) },
                            onClick = { daw.edit { it.removeClip(trackId, clipId) }; menu = null },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackHead(daw: Daw, track: Track) {
    var menu by remember { mutableStateOf(false) }
    val selected = daw.trackId == track.id
    Row(
        Modifier.fillMaxWidth().height(rowHeight)
            .background(if (selected) RowLight else Bar)
            .combinedClickable(onLongClick = { menu = true }) {
                if (!selected) {
                    daw.trackId = track.id
                    daw.clipId = track.clips.firstOrNull()?.id ?: 0
                }
            }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).background(trackColor(track.id)))
        Column(Modifier.padding(start = 12.dp)) {
            Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(
                    when (track.kind) {
                        Kind.DRUMS -> R.string.drums
                        Kind.SAMPLER -> R.string.sampler
                        Kind.INSTRUMENT -> R.string.instrument
                        Kind.PLUGIN -> R.string.plugin
                    },
                ),
                style = MaterialTheme.typography.labelSmall, color = Dim,
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.remove_track)) },
                onClick = { daw.edit { it.removeTrack(track.id) }; menu = false }, // undo brings it back
            )
        }
    }
}

@Composable
private fun AddTrack(daw: Daw) {
    var menu by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf(false) }
    if (catalog) CatalogDialog(daw) { catalog = false }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) daw.addPlugin(uri)
    }
    Box(Modifier.padding(12.dp)) {
        val kinds = listOf(
            Kind.INSTRUMENT to stringResource(R.string.synth), Kind.DRUMS to stringResource(R.string.drums),
            Kind.SAMPLER to stringResource(R.string.sampler),
        )
        if (daw.song.tracks.size < MAX_TRACKS) TextKey(stringResource(R.string.add_track)) { menu = true }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            kinds.forEach { (kind, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = {
                        daw.edit { it.addTrack("$name ${it.tracks.size + 1}", kind) }
                        daw.song.tracks.lastOrNull()?.let { daw.trackId = it.id; daw.clipId = 0 }
                        menu = false
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.plugin_catalog)) },
                onClick = { catalog = true; menu = false },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.plugin_file)) },
                onClick = { picker.launch(arrayOf("application/wasm", "application/gzip", "application/x-gzip", "application/octet-stream")); menu = false },
            )
        }
    }
}
