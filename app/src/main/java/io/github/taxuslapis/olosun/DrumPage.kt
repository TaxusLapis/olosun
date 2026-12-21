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

/** The ten pads of a drum track and the settings of the one last hit. */
@Composable
fun DrumPage(daw: Daw, track: Track, modifier: Modifier = Modifier) {
    val trackId = track.id
    val names = stringArrayResource(R.array.drum_names)
    var picked by rememberSaveable(trackId) { mutableIntStateOf(PADS - 1) } // the kick
    var target by rememberSaveable { mutableIntStateOf(0) } // survive the file picker
    var targetPad by rememberSaveable { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) daw.loadPad(target, targetPad, uri)
    }
    val pad = track.kit[picked]
    val color = trackColor(trackId)
    fun change(to: (Pad) -> Pad): (Song) -> Song = { song ->
        song.updateTrack(trackId) { t -> t.copy(kit = t.kit.mapIndexed { i, p -> if (i == picked) to(p) else p }) }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // kick and snare in the bottom row, under the thumbs
        for (row in listOf(0 until PADS / 2, PADS / 2 until PADS)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in row) {
                    TextKey(names[i], Modifier.weight(1f).height(64.dp), on = i == picked, inset = 4.dp) {
                        picked = i
                        daw.preview(drumKeys[i])
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                @Composable
                fun knob(param: PadParam, name: Int, format: (Float) -> String) = Knob(
                    param, pad[param], stringResource(name), color, format,
                    hear = { v -> daw.hear(change { it.with(param, v) }) },
                    commit = { v -> daw.edit(change { it.with(param, v) }) },
                )
                knob(PadParam.LEVEL, R.string.volume_knob) { "${(it * 100).roundToInt()} %" }
                knob(PadParam.TUNE, R.string.semitones) { "%+d".format(it.roundToInt()) }
                knob(PadParam.DECAY, R.string.decay) { "${(it * 100).roundToInt()} %" }
                knob(PadParam.PAN, R.string.pan) { "%+d".format((it * 100).roundToInt()) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    pad.sample?.name ?: stringResource(R.string.built_in), color = Dim, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                )
                TextKey(stringResource(R.string.load_sample)) {
                    target = trackId
                    targetPad = picked
                    picker.launch(arrayOf("audio/*", "application/octet-stream"))
                }
                if (pad.sample != null) {
                    TextKey(stringResource(R.string.built_in)) { daw.edit(change { it.copy(sample = null) }) }
                }
            }
        }
    }
}
