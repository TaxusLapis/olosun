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

/** The effects of the selected track, and the limiter on the sum of all. */
@Composable
fun FxPage(daw: Daw, modifier: Modifier = Modifier) {
    val song = daw.preview ?: daw.song
    val track = song.track(daw.trackId)
    val color = track?.let { trackColor(it.id) } ?: Ink
    Row(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        fun change(t: Int, param: FxParam, v: Float): (Song) -> Song = { s ->
            s.updateTrack(t) { old -> old.copy(fx = old.fx.toMutableList().also { it[param.ordinal] = v }) }
        }

        @Composable
        fun knob(param: FxParam, name: Int, format: (Float) -> String) {
            if (track == null) return
            Knob(
                param, track.fx[param.ordinal], stringResource(name), color, format,
                hear = { daw.hear(change(track.id, param, it)) }, commit = { daw.edit(change(track.id, param, it)) },
            )
        }
        val db = { v: Float -> "%+.1f dB".format(v) }
        val percent = { v: Float -> "${(v * 100).roundToInt()} %" }
        val seconds = { v: Float -> if (v < 1) "${(v * 1000).roundToInt()} ms" else "%.1f s".format(v) }

        if (track != null) {
            Column {
                Heading(stringResource(R.string.equalizer))
                Row {
                    knob(FxParam.EQ_LOW, R.string.eq_low, db)
                    knob(FxParam.EQ_HIGH, R.string.eq_high, db)
                }
                Row {
                    knob(FxParam.EQ_MID, R.string.eq_mid, db)
                    knob(FxParam.EQ_MID_FREQ, R.string.eq_frequency) { "${it.roundToInt()} Hz" }
                }
            }
            Column {
                Heading(stringResource(R.string.compressor))
                Row {
                    knob(FxParam.COMP_THRESHOLD, R.string.threshold, db)
                    knob(FxParam.COMP_RATIO, R.string.ratio) { "%.1f : 1".format(it) }
                    knob(FxParam.COMP_GAIN, R.string.makeup, db)
                }
                Row {
                    knob(FxParam.COMP_ATTACK, R.string.attack, seconds)
                    knob(FxParam.COMP_RELEASE, R.string.release, seconds)
                }
            }
            Column(Modifier.width(272.dp)) {
                Heading(stringResource(R.string.delay))
                Choice(
                    track.fx[FxParam.DELAY_TIME.ordinal].roundToInt(),
                    listOf(R.string.sixteenth, R.string.eighth, R.string.dotted_eighth, R.string.quarter, R.string.half),
                ) { i -> daw.edit(change(track.id, FxParam.DELAY_TIME, i.toFloat())) }
                Row {
                    knob(FxParam.DELAY_MIX, R.string.amount, percent)
                    knob(FxParam.DELAY_FEEDBACK, R.string.feedback, percent)
                }
            }
            Column {
                Heading(stringResource(R.string.reverb))
                Row {
                    knob(FxParam.REVERB_MIX, R.string.amount, percent)
                    knob(FxParam.REVERB_SIZE, R.string.room_size, percent)
                }
                knob(FxParam.REVERB_DAMP, R.string.damping, percent)
            }
        }
        Column {
            Heading(stringResource(R.string.master))
            Knob(
                CeilingScale, song.limiter, stringResource(R.string.limiter), Ink, db,
                hear = { v -> daw.hear { it.copy(limiter = v) } },
                commit = { v -> daw.edit { it.copy(limiter = v) } },
            )
        }
    }
}
