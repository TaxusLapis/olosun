package io.github.taxuslapis.olosun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val stripWidth = 120.dp
private val masterWidth = 144.dp // room for the limiter knob

@Composable
fun Mixer(daw: Daw, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxSize()) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            daw.song.tracks.forEach { track ->
                androidx.compose.runtime.key(track.id) { Strip(daw, track) }
            }
        }
        Column(
            Modifier.width(masterWidth).fillMaxHeight().background(Bar).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val name = stringResource(R.string.master)
            Text(name, style = MaterialTheme.typography.titleSmall)
            Fader(
                daw.song.master, Ink, stringResource(R.string.volume, name), Modifier.weight(1f).padding(top = 8.dp),
                onMove = { v -> daw.hear { it.copy(master = v) } },
                onDone = { v -> daw.edit { it.copy(master = v) } },
            )
            Knob(
                CeilingScale, (daw.preview ?: daw.song).limiter, stringResource(R.string.limiter), Ink, { "%+.1f dB".format(it) },
                hear = { v -> daw.hear { it.copy(limiter = v) } },
                commit = { v -> daw.edit { it.copy(limiter = v) } },
            )
        }
    }
}

@Composable
private fun Strip(daw: Daw, track: Track) {
    Column(
        Modifier.width(stripWidth).fillMaxHeight()
            .background(if (daw.trackId == track.id) RowLight else Color.Transparent)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).background(trackColor(track.id)))

        var pan by remember(track.pan) { mutableFloatStateOf(track.pan) }
        val panLabel = stringResource(R.string.pan)
        Slider(
            value = pan,
            onValueChange = { v ->
                pan = v
                daw.hear { song -> song.updateTrack(track.id) { it.copy(pan = v) } }
            },
            onValueChangeFinished = { daw.edit { song -> song.updateTrack(track.id) { it.copy(pan = pan) } } },
            valueRange = -1f..1f,
            // same colour on both sides: pan has no "amount", only a position
            colors = SliderDefaults.colors(activeTrackColor = Line, inactiveTrackColor = Line),
            modifier = Modifier.semantics { contentDescription = panLabel },
        )
        val percent = (pan * 100).roundToInt()
        Text(
            if (percent == 0) "C" else if (percent < 0) "L ${-percent}" else "R $percent",
            color = Dim, style = MaterialTheme.typography.labelMedium,
        )
        Fader(
            track.volume, trackColor(track.id), stringResource(R.string.volume, track.name), Modifier.weight(1f).heightIn(min = 48.dp),
            onMove = { v -> daw.hear { song -> song.updateTrack(track.id) { it.copy(volume = v) } } },
            onDone = { v -> daw.edit { song -> song.updateTrack(track.id) { it.copy(volume = v) } } },
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextKey(stringResource(R.string.mute), on = track.mute) {
                daw.edit { song -> song.updateTrack(track.id) { it.copy(mute = !it.mute) } }
            }
            TextKey(stringResource(R.string.solo), on = track.solo) {
                daw.edit { song -> song.updateTrack(track.id) { it.copy(solo = !it.solo) } }
            }
        }
    }
}

/** Vertical level control, 0..1. One undo step per gesture. */
@Composable
private fun Fader(
    value: Float,
    color: Color,
    label: String,
    modifier: Modifier,
    onMove: (Float) -> Unit,
    onDone: (Float) -> Unit,
) {
    var shown by remember(value) { mutableFloatStateOf(value) }
    var from by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(1f) }
    fun move(y: Float) {
        shown = (1f - y / height).coerceIn(0f, 1f)
        onMove(shown)
    }
    val touch = object : Touch() {
        override fun tap(at: Offset) { move(at.y); onDone(shown) }
        override fun dragStart(at: Offset) { from = at.y; move(at.y) }
        override fun drag(total: Offset) = move(from + total.y)
        override fun dragEnd() = onDone(shown)
    }
    Canvas(
        modifier.width(64.dp).onSizeChanged { height = it.height.toFloat().coerceAtLeast(1f) }.touch(touch)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                setProgress { v -> shown = v.coerceIn(0f, 1f); onDone(shown); true }
            },
    ) {
        val top = size.height * (1f - shown)
        drawRect(Line, style = Stroke(1.dp.toPx()))
        drawRect(color.copy(alpha = 0.35f), Offset(0f, top), Size(size.width, size.height - top))
        drawRect(color, Offset(0f, (top - 4.dp.toPx()).coerceAtMost(size.height - 8.dp.toPx()).coerceAtLeast(0f)), Size(size.width, 8.dp.toPx()))
    }
}
