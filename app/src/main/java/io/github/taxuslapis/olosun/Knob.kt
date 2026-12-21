package io.github.taxuslapis.olosun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))

/** Mutually exclusive keys for a stepped setting. */
@Composable
fun Choice(selected: Int, names: List<Int>, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        names.forEachIndexed { i, name ->
            val room = if (name == R.string.wave_hyper) 1.3f else 1f // the longest word
            TextKey(stringResource(name), Modifier.weight(room), on = selected == i, inset = 2.dp) { onPick(i) }
        }
    }
}

fun percent(v: Float) = "${(v * 100).roundToInt()} %"
fun hertz(v: Float) = if (v < 1000) "${v.roundToInt()} Hz" else "%.1f kHz".format(v / 1000)
fun seconds(v: Float) = if (v < 1) "${(v * 1000).roundToInt()} ms" else "%.1f s".format(v)

/**
 * Drag up or down to turn, two fingers or the keys beside it for single steps, double tap for the preset value.
 * [hear] follows the finger, [commit] makes the undo step.
 */
@Composable
fun Knob(
    param: Scale,
    value: Float,
    label: String,
    color: Color,
    format: (Float) -> String,
    hear: (Float) -> Unit,
    commit: (Float) -> Unit,
    stepped: Boolean = false, // whole numbers only
) {
    var shown by remember(value) { mutableFloatStateOf(value) }
    var start by remember { mutableFloatStateOf(0f) }
    var carry by remember { mutableFloatStateOf(0f) } // finger travel not yet turned into whole steps
    val stepPx = with(LocalDensity.current) { 60.dp.toPx() }
    val latestHear by rememberUpdatedState(hear)
    val latestCommit by rememberUpdatedState(commit)
    fun turn(to: Float) {
        shown = if (stepped) to.roundToInt().toFloat() else to
        latestHear(shown)
    }
    fun done() = latestCommit(shown)
    val touch = object : Touch() {
        override fun doubleTap(at: Offset) { turn(param.preset); done() }
        override fun dragStart(at: Offset) { start = param.position(shown) }
        override fun drag(total: Offset) = turn(param.value(start - total.y / 600f))
        override fun dragEnd() = done()
        // two fingers: up or down, one step for every stretch of travel
        override fun transform(centre: Offset, pan: Offset, zoom: Float) {
            carry -= pan.y
            val steps = (carry / stepPx).toInt()
            if (steps == 0) return
            carry -= steps * stepPx
            turn(param.step(shown, steps))
        }
        override fun transformEnd() { carry = 0f; done() }
    }
    fun nudge(n: Int) { turn(param.step(shown, n)); done() }
    Column(Modifier.width(128.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepKey(R.drawable.ic_minus, stringResource(R.string.decrease, label)) { nudge(-1) }
            Canvas(
                Modifier.size(72.dp).touch(touch).semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(param.position(shown), 0f..1f)
                    setProgress { p -> turn(param.value(p)); done(); true }
                },
            ) { dial(param.position(shown), color) }
            StepKey(R.drawable.ic_plus, stringResource(R.string.increase, label)) { nudge(1) }
        }
        Text(label, color = Dim, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
        Text(format(shown), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

/** A narrow tall key beside a knob: one tap, one step. */
@Composable
private fun StepKey(icon: Int, label: String, onClick: () -> Unit) {
    Box(
        Modifier.width(28.dp).height(56.dp).clip(RoundedCornerShape(2.dp)).background(RowLight)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), null, Modifier.size(16.dp), tint = Ink) }
}

private fun DrawScope.dial(position: Float, color: Color) {
    val width = 7.dp.toPx()
    val inset = Offset(width / 2, width / 2)
    val box = Size(size.width - width, size.height - width)
    drawArc(Faint, 135f, 270f, useCenter = false, topLeft = inset, size = box, style = Stroke(width))
    drawArc(color, 135f, 270f * position, useCenter = false, topLeft = inset, size = box, style = Stroke(width))
    val angle = (135 + 270 * position) * PI.toFloat() / 180
    val direction = Offset(cos(angle), sin(angle))
    val radius = box.width / 2
    drawLine(Ink, center + direction * (radius * 0.4f), center + direction * (radius * 0.85f), 4.dp.toPx(), StrokeCap.Round)
}
