package io.github.taxuslapis.olosun

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

private val audioTypes = arrayOf("audio/*", "application/octet-stream")

/** The zones of a sampler track: which recording sounds on which keys, and how it is played. */
@Composable
fun SamplerZones(daw: Daw, track: Track) {
    val trackId = track.id
    val zones = track.zones
    var picked by rememberSaveable(trackId) { mutableIntStateOf(0) }
    var target by rememberSaveable { mutableIntStateOf(0) } // survives the file picker
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) daw.addZones(target, uris)
    }
    val index = picked.coerceIn(0, maxOf(0, zones.size - 1))
    val zone = zones.getOrNull(index)

    fun change(to: (List<Zone>) -> List<Zone>): (Song) -> Song = { song -> song.updateTrack(trackId) { it.copy(zones = to(it.zones)) } }
    fun one(to: (Zone) -> Zone) = change { list -> list.mapIndexed { i, z -> if (i == index) to(z) else z } }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(184.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (zones.size < MAX_ZONES) {
                TextKey(stringResource(R.string.add_samples), Modifier.fillMaxWidth()) {
                    target = trackId
                    picker.launch(audioTypes)
                }
            }
            zones.forEachIndexed { i, z ->
                TextKey(z.sample.name.take(16), Modifier.fillMaxWidth(), on = i == index, inset = 4.dp) {
                    picked = i
                    daw.preview(z[ZoneParam.ROOT].roundToInt())
                }
            }
            if (zone != null) {
                TextKey(stringResource(R.string.spread_keys), Modifier.fillMaxWidth()) { daw.edit(change { it.spread() }) }
                TextKey(stringResource(R.string.remove_zone), Modifier.fillMaxWidth()) {
                    daw.edit(change { list -> list.filterIndexed { i, _ -> i != index } })
                }
            }
        }
        if (zone == null) {
            Text(stringResource(R.string.no_samples), color = Dim, modifier = Modifier.weight(1f).padding(16.dp))
            return@Row
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val color = trackColor(trackId)
            SampleView(zone, color, hear = { z -> daw.hear(one { z }) }, commit = { z -> daw.edit(one { z }) })
            KeyMap(zones, index, color)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) {
                    val modes = listOf(R.string.loop_off, R.string.loop_forward, R.string.loop_back_forth)
                    Choice(zone[ZoneParam.LOOP_MODE].roundToInt(), modes) { i ->
                        daw.edit(one { it.with(ZoneParam.LOOP_MODE, i.toFloat()) })
                    }
                }
                TextKey(stringResource(R.string.reverse), on = zone[ZoneParam.REVERSE] >= 0.5f) {
                    daw.edit(one { it.with(ZoneParam.REVERSE, 1 - it[ZoneParam.REVERSE]) })
                }
            }

            val notes = stringArrayResource(R.array.note_names)
            val key = { v: Float -> v.roundToInt().let { notes[it % 12] + (it / 12 - 1) } }
            val share = { v: Float -> "%.1f %%".format(v * 100) }
            val percent = { v: Float -> "${(v * 100).roundToInt()} %" }
            val whole = { v: Float -> "${v.roundToInt()}" }

            @Composable
            fun knob(param: ZoneParam, name: Int, format: (Float) -> String, stepped: Boolean = false) = Knob(
                param, zone[param], stringResource(name), color, format,
                hear = { v -> daw.hear(one { it.with(param, v) }) },
                commit = { v -> daw.edit(one { it.with(param, v) }) },
                stepped = stepped,
            )
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                knob(ZoneParam.ROOT, R.string.root_key, key, true)
                knob(ZoneParam.TUNE, R.string.fine, { "%+d ct".format(it.roundToInt()) }, true)
                knob(ZoneParam.KEY_LOW, R.string.key_low, key, true)
                knob(ZoneParam.KEY_HIGH, R.string.key_high, key, true)
                knob(ZoneParam.VEL_LOW, R.string.velocity_low, whole, true)
                knob(ZoneParam.VEL_HIGH, R.string.velocity_high, whole, true)
                knob(ZoneParam.VOLUME, R.string.volume_knob, percent)
                knob(ZoneParam.PAN, R.string.pan, { "%+d".format((it * 100).roundToInt()) })
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                knob(ZoneParam.START, R.string.sample_start, share)
                knob(ZoneParam.END, R.string.sample_end, share)
                knob(ZoneParam.LOOP_START, R.string.loop_start, share)
                knob(ZoneParam.LOOP_END, R.string.loop_end, share)
                knob(ZoneParam.CROSSFADE, R.string.crossfade, percent)
            }
        }
    }
}

/** The recording with its start and end, and the loop between them; drag the nearest line. */
@Composable
private fun SampleView(zone: Zone, color: Color, hear: (Zone) -> Unit, commit: (Zone) -> Unit) {
    var view by remember { mutableFloatStateOf(1f) }
    var marker by remember { mutableStateOf(ZoneParam.START) }
    var from by remember { mutableFloatStateOf(0f) }
    var moved by remember { mutableStateOf<Zone?>(null) }
    val latest by rememberUpdatedState(zone)
    val latestHear by rememberUpdatedState(hear)
    val latestCommit by rememberUpdatedState(commit)
    val shown = moved ?: zone
    val looped = shown[ZoneParam.LOOP_MODE] >= 0.5f
    val label = stringResource(R.string.waveform)
    val half = with(LocalDensity.current) { 64.dp.toPx() }
    // loudest value in each of 800 stretches
    val peaks = remember(zone.sample) {
        val s = zone.sample
        FloatArray(800) { i ->
            val a = (i.toLong() * s.frames / 800).toInt()
            val b = maxOf(a + 1, ((i + 1L) * s.frames / 800).toInt()).coerceAtMost(s.frames)
            var top = 0f
            for (j in a * s.channels until b * s.channels) top = maxOf(top, abs(s.data[j]))
            top.coerceAtMost(1f)
        }
    }
    fun move(x: Float) {
        val next = latest.with(marker, x / view)
        moved = next
        latestHear(next)
    }
    val touch = object : Touch() {
        override fun dragStart(at: Offset) {
            val loop = latest[ZoneParam.LOOP_MODE] >= 0.5f
            // loop lines are taken in the lower half, start and end in the upper one, so they can sit together
            val lines = if (loop && at.y > half) listOf(ZoneParam.LOOP_START, ZoneParam.LOOP_END)
            else listOf(ZoneParam.START, ZoneParam.END)
            marker = lines.minBy { abs(latest[it] * view - at.x) }
            from = latest[marker] * view
        }
        override fun drag(total: Offset) = move(from + total.x)
        override fun dragEnd() {
            moved?.let(latestCommit)
            moved = null
        }
    }
    Canvas(
        Modifier.fillMaxWidth().height(128.dp).background(Bar).onSizeChanged { view = it.width.toFloat().coerceAtLeast(1f) }
            .touch(touch).semantics { contentDescription = label },
    ) {
        val middle = size.height / 2
        val width = size.width / peaks.size
        for (i in peaks.indices) {
            val inside = i.toFloat() / peaks.size in shown[ZoneParam.START]..shown[ZoneParam.END]
            val h = maxOf(1f, peaks[i] * middle)
            drawRect(if (inside) color else Faint, Offset(i * width, middle - h), Size(width, 2 * h))
        }
        fun line(param: ZoneParam, c: Color, top: Float) {
            val x = shown[param] * size.width
            drawLine(c, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
            val knob = 14.dp.toPx()
            drawRect(c, Offset((x - knob / 2).coerceIn(0f, size.width - knob), top), Size(knob, knob))
        }
        line(ZoneParam.START, Ink, 0f)
        line(ZoneParam.END, Ink, 0f)
        if (looped) {
            line(ZoneParam.LOOP_START, Accent, size.height - 14.dp.toPx())
            line(ZoneParam.LOOP_END, Accent, size.height - 14.dp.toPx())
        }
    }
}

/** All 128 keys from left to right, one bar per zone; the higher a bar sits, the harder the hit it answers to. */
@Composable
private fun KeyMap(zones: List<Zone>, picked: Int, color: Color) {
    val label = stringResource(R.string.key_map)
    Canvas(Modifier.fillMaxWidth().height(56.dp).background(Bar).semantics { contentDescription = label }) {
        val key = size.width / 128
        for (c in 0..127 step 12) drawLine(Faint, Offset(c * key, 0f), Offset(c * key, size.height))
        zones.forEachIndexed { i, z ->
            val left = z[ZoneParam.KEY_LOW] * key
            val top = size.height * (1 - z[ZoneParam.VEL_HIGH] / 127)
            val bottom = size.height * (1 - (z[ZoneParam.VEL_LOW] - 1) / 127)
            val box = Size((z[ZoneParam.KEY_HIGH] + 1) * key - left, bottom - top)
            drawRect(color.copy(alpha = if (i == picked) 0.8f else 0.25f), Offset(left, top), box)
            drawRect(Ink, Offset(z[ZoneParam.ROOT] * key, top), Size(key, box.height), alpha = if (i == picked) 1f else 0.4f)
        }
    }
}
