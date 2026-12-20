package io.github.taxuslapis.olosun

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

private typealias P = SynthParam

/** Changes one track's sound: [set] is heard while a finger moves, [commit] makes the undo step. */
private class Editor(private val daw: Daw, val track: Track) {
    val sound get() = track.sound
    private fun change(to: (Sound) -> Sound): (Song) -> Song = { song -> song.updateTrack(track.id) { it.copy(sound = to(it.sound)) } }
    fun hear(to: (Sound) -> Sound) = daw.hear(change(to))
    fun commit(to: (Sound) -> Sound) = daw.edit(change(to))
}

@Composable
fun SynthPage(daw: Daw, modifier: Modifier = Modifier) {
    val track = (daw.preview ?: daw.song).track(daw.trackId)
    if (track == null || track.kind != Kind.INSTRUMENT) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.no_synth), color = Dim, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
        }
        return
    }
    val editor = Editor(daw, track)
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var presets by remember { mutableStateOf(false) }

    Row(modifier.fillMaxSize()) {
        Column(Modifier.width(166.dp).fillMaxHeight().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(R.string.oscillators, R.string.filters, R.string.envelopes, R.string.unison).forEachIndexed { i, name ->
                TextKey(stringResource(name), Modifier.fillMaxWidth(), on = tab == i) { tab = i }
            }
            Spacer(Modifier.weight(1f))
            Box {
                TextKey(stringResource(R.string.sounds), Modifier.fillMaxWidth()) { presets = true }
                DropdownMenu(expanded = presets, onDismissRequest = { presets = false }) {
                    val names = listOf(R.string.preset_pluck, R.string.preset_lead, R.string.preset_pad, R.string.preset_bass, R.string.preset_acid)
                    Preset.entries.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(stringResource(names[preset.ordinal])) },
                            onClick = { editor.commit(preset::applyTo); presets = false },
                        )
                    }
                }
            }
        }
        // scrolls when a large font or a low divider leaves too little room
        Box(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp)) {
            when (tab) {
                0 -> Oscillators(daw, editor)
                1 -> Filters(editor)
                2 -> Envelopes(editor)
                else -> Unison(editor)
            }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))

/** Mutually exclusive keys for a stepped parameter. */
@Composable
private fun Choice(editor: Editor, param: P, names: List<Int>) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        names.forEachIndexed { i, name ->
            val room = if (name == R.string.wave_hyper) 1.3f else 1f // the longest word
            TextKey(stringResource(name), Modifier.weight(room), on = editor.sound[param].roundToInt() == i, inset = 2.dp) {
                editor.commit { it.with(param, i.toFloat()) }
            }
        }
    }
}

@Composable
private fun Oscillators(daw: Daw, editor: Editor) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Oscillator(daw, editor, 0)
        Oscillator(daw, editor, 1)
        Column(Modifier.width(272.dp)) {
            Heading(stringResource(R.string.mix))
            Row {
                Knob(editor, P.OSC_MIX, R.string.osc_mix) { "${(100 - it * 100).roundToInt()} : ${(it * 100).roundToInt()}" }
                Knob(editor, P.SUB, R.string.sub, ::percent)
            }
            Row {
                Knob(editor, P.VOLUME, R.string.volume_knob, ::percent)
                Knob(editor, P.FM, R.string.fm, ::percent)
            }
        }
    }
}

@Composable
private fun RowScope.Oscillator(daw: Daw, editor: Editor, index: Int) {
    val waveParam = if (index == 0) P.OSC1_WAVE else P.OSC2_WAVE
    val shape = editor.sound[waveParam].roundToInt()
    val wave = if (index == 0) editor.sound.wave1 else editor.sound.wave2
    val trackId = editor.track.id
    var target by rememberSaveable { mutableIntStateOf(0) } // survives the file picker
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) daw.loadWave(target, index, uri)
    }
    Column(Modifier.weight(1f)) {
        Heading(stringResource(if (index == 0) R.string.oscillator_1 else R.string.oscillator_2))
        Choice(editor, waveParam, listOf(R.string.wave_saw, R.string.wave_pulse, R.string.wave_triangle, R.string.wave_sine, R.string.wave_own, R.string.wave_hyper))
        Box {
            WaveView(editor, index)
            val label = when {
                shape != 4 -> null
                wave == null -> stringResource(R.string.no_wave)
                wave.frames > 1 -> stringResource(R.string.wave_frame, wave.name, frameAt(editor.sound, index) + 1, wave.frames)
                else -> wave.name
            }
            if (label != null) {
                Text(
                    label, Modifier.padding(8.dp).fillMaxWidth(0.6f), color = Dim, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                )
            }
            if (shape == 4) {
                TextKey(stringResource(R.string.load), Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    target = trackId
                    picker.launch(arrayOf("audio/*", "application/octet-stream"))
                }
            }
        }
        Row(Modifier.padding(top = 8.dp)) {
            // one knob for the shape: pulse width, or how far the HyperSaw spreads
            if (shape == 1 || shape == 5) {
                val name = if (shape == 1) R.string.width else R.string.spread
                Knob(editor, if (index == 0) P.OSC1_WIDTH else P.OSC2_WIDTH, name, ::percent)
            }
            if (shape == 4 && (wave?.frames ?: 0) > 1) {
                Knob(editor, if (index == 0) P.OSC1_POS else P.OSC2_POS, R.string.position, ::percent)
            }
            if (index == 1) {
                Knob(editor, P.OSC2_SEMI, R.string.semitones, steps = true) { "%+d".format(it.roundToInt()) }
                Knob(editor, P.OSC2_FINE, R.string.fine) { "%+d ct".format(it.roundToInt()) }
            }
        }
    }
}

private fun frameAt(sound: Sound, index: Int): Int {
    val wave = (if (index == 0) sound.wave1 else sound.wave2) ?: return 0
    return (sound[if (index == 0) P.OSC1_POS else P.OSC2_POS] * (wave.frames - 1)).roundToInt()
}

/** One cycle of what the oscillator plays. */
@Composable
private fun WaveView(editor: Editor, index: Int) {
    val sound = editor.sound
    val shape = sound[if (index == 0) P.OSC1_WAVE else P.OSC2_WAVE].roundToInt()
    val width = sound[if (index == 0) P.OSC1_WIDTH else P.OSC2_WIDTH]
    val wave = if (index == 0) sound.wave1 else sound.wave2
    val frame = frameAt(sound, index)
    val color = trackColor(editor.track.id)
    val label = stringResource(R.string.waveform)
    Canvas(Modifier.fillMaxWidth().height(128.dp).background(Bar).semantics { contentDescription = label }) {
        fun level(phase: Float): Float = when (shape) {
            1 -> if (phase < width) 1f else -1f
            2 -> 4 * abs(phase - 0.5f) - 1
            3 -> sin(2 * PI.toFloat() * phase)
            4 -> wave?.samples?.get(frame * WAVE_SIZE + (phase * (WAVE_SIZE - 1)).toInt()) ?: (2 * phase - 1) // the engine plays the saw
            else -> 2 * phase - 1
        }
        val middle = size.height / 2
        drawLine(Faint, Offset(0f, middle), Offset(size.width, middle))
        // two cycles of the simple shapes read better; an own wave gets the whole width
        val cycles = if (shape == 4) 1 else 2
        val points = 480
        if (shape == 5) { // the detuned saws around the middle one, which level() draws
            for (offset in listOf(-1f, -0.63f, -0.31f, 0.29f, 0.65f, 1f)) {
                val saw = Path()
                for (i in 0..points) {
                    val x = size.width * i / points
                    val phase = (i.toFloat() * cycles / points * (1 + offset * width * 0.06f) + offset * width * 0.2f).mod(1f)
                    val y = middle - (2 * phase - 1) * (middle - 16.dp.toPx())
                    if (i == 0) saw.moveTo(x, y) else saw.lineTo(x, y)
                }
                drawPath(saw, color.copy(alpha = 0.45f), style = Stroke(1.dp.toPx()))
            }
        }
        val line = Path()
        val area = Path().apply { moveTo(0f, middle) }
        for (i in 0..points) {
            val x = size.width * i / points
            val y = middle - level((i.toFloat() * cycles / points) % 1f) * (middle - 16.dp.toPx())
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            area.lineTo(x, y)
        }
        area.lineTo(size.width, middle)
        drawPath(area, color.copy(alpha = 0.25f))
        drawPath(line, color, style = Stroke(3.dp.toPx()))
    }
}

/** Several detuned voices per note, spread from left to right. */
@Composable
private fun Unison(editor: Editor) {
    val voices = editor.sound[P.UNISON].roundToInt()
    val detune = editor.sound[P.UNI_DETUNE]
    val width = editor.sound[P.UNI_WIDTH]
    val color = trackColor(editor.track.id)
    val label = stringResource(R.string.voice_picture)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.width(400.dp)) {
            Heading(stringResource(R.string.unison))
            Row {
                Knob(editor, P.UNISON, R.string.voices, steps = true) { "${it.roundToInt()}" }
                Knob(editor, P.UNI_DETUNE, R.string.detune, ::percent)
                Knob(editor, P.UNI_WIDTH, R.string.stereo_width, ::percent)
            }
            Text(stringResource(R.string.voice_limit), color = Dim, style = MaterialTheme.typography.labelMedium)
        }
        Column(Modifier.weight(1f)) {
            Heading(label)
            // across: left to right; up: higher
            Canvas(Modifier.fillMaxWidth().height(180.dp).background(Bar).semantics { contentDescription = label }) {
                drawLine(Faint, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height))
                for (i in 0 until voices) {
                    val offset = if (voices == 1) 0f else 2f * i / (voices - 1) - 1
                    val at = center + Offset(offset * width * size.width * 0.45f, -offset * detune * size.height * 0.4f)
                    drawCircle(color, 8.dp.toPx(), at)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.left), color = Dim, style = MaterialTheme.typography.labelMedium)
                Text(stringResource(R.string.right), color = Dim, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun Filters(editor: Editor) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        listOf(
            listOf(P.F1_MODE, P.F1_CUTOFF, P.F1_RESO) to R.string.filter_1,
            listOf(P.F2_MODE, P.F2_CUTOFF, P.F2_RESO) to R.string.filter_2,
        ).forEach { (params, name) ->
            val (mode, cutoff, reso) = params
            Column(Modifier.weight(1f)) {
                Heading(stringResource(name))
                Choice(editor, mode, listOf(R.string.low_pass, R.string.band_pass, R.string.high_pass))
                Row {
                    Knob(editor, cutoff, R.string.cutoff, ::hertz)
                    Knob(editor, reso, R.string.resonance, ::percent)
                }
                FilterView(editor, editor.sound[mode].roundToInt(), editor.sound[cutoff], editor.sound[reso])
            }
        }
        Column(Modifier.width(272.dp)) {
            Heading(stringResource(R.string.together))
            Choice(editor, P.ROUTING, listOf(R.string.serial, R.string.parallel))
            Row {
                Knob(editor, P.DRIVE, R.string.drive, ::percent)
                val octaves = stringResource(R.string.octaves)
                Knob(editor, P.ENV_AMOUNT, R.string.env_amount) { "%+.1f %s".format(it, octaves) }
            }
            Knob(editor, P.KEY_TRACK, R.string.key_track, ::percent)
        }
    }
}

/** Frequency response, 20 Hz to 20 kHz, of the same filter the engine runs. */
@Composable
private fun FilterView(editor: Editor, mode: Int, cutoff: Float, resonance: Float) {
    val color = trackColor(editor.track.id)
    Canvas(Modifier.fillMaxWidth().padding(top = 8.dp).height(96.dp).background(Bar)) {
        val k = 2 - 1.94f * resonance
        val line = Path()
        val area = Path().apply { moveTo(0f, size.height) }
        for (i in 0..200) {
            val r = 20f * 1000f.pow(i / 200f) / cutoff
            val top = when (mode) { 0 -> 1f; 1 -> r; else -> r * r }
            val gain = top / sqrt((1 - r * r) * (1 - r * r) + k * k * r * r)
            val db = 20 * log10(gain.coerceAtLeast(1e-4f))
            val x = size.width * i / 200
            val y = size.height * ((26f - db) / 62f).coerceIn(0f, 1f)
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            area.lineTo(x, y)
        }
        area.lineTo(size.width, size.height)
        drawPath(area, color.copy(alpha = 0.25f))
        drawPath(line, color, style = Stroke(3.dp.toPx()))
    }
}

@Composable
private fun Envelopes(editor: Editor) {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Envelope(editor, R.string.amp_envelope, listOf(P.AMP_ATTACK, P.AMP_DECAY, P.AMP_SUSTAIN, P.AMP_RELEASE))
        Envelope(editor, R.string.filter_envelope, listOf(P.FILTER_ATTACK, P.FILTER_DECAY, P.FILTER_SUSTAIN, P.FILTER_RELEASE))
    }
}

@Composable
private fun RowScope.Envelope(editor: Editor, name: Int, params: List<P>) {
    val (attack, decay, sustain, release) = params
    var view by remember { mutableStateOf(IntSize.Zero) }
    var handle by remember { mutableIntStateOf(0) }
    var from by remember { mutableStateOf(Offset.Zero) }
    var moved by remember { mutableStateOf<Sound?>(null) }
    val latest by rememberUpdatedState(editor)
    val shown = moved ?: editor.sound
    val color = trackColor(editor.track.id)
    val title = stringResource(name)

    // the times share the width: attack, decay, a held stretch, release
    fun unit() = view.width / 4f
    fun points(sound: Sound): List<Offset> {
        val top = view.height * 0.1f
        val base = view.height * 0.95f
        val level = base - (base - top) * sound[sustain]
        val a = attack.position(sound[attack]) * unit() + unit() * 0.05f
        val d = a + decay.position(sound[decay]) * unit()
        val s = d + unit() * 0.6f
        return listOf(Offset(a, top), Offset(d, level), Offset(s, level), Offset(s + release.position(sound[release]) * unit(), base))
    }

    fun dragged(at: Offset): Sound {
        val now = latest.sound
        val p = points(moved ?: now)
        val width = unit()
        return when (handle) {
            0 -> now.with(attack, attack.value((at.x - width * 0.05f) / width))
            1 -> now.with(decay, decay.value((at.x - p[0].x) / width))
                .with(sustain, 1 - (at.y - view.height * 0.1f) / (view.height * 0.85f))
            else -> now.with(release, release.value((at.x - p[2].x) / width))
        }
    }

    val touch = object : Touch() {
        override fun dragStart(at: Offset) {
            val p = points(latest.sound)
            handle = listOf(p[0], p[1], p[3]).map { (it - at).getDistanceSquared() }.let { d -> d.indexOf(d.min()) }
            from = at
        }
        override fun drag(total: Offset) {
            val next = dragged(from + total)
            moved = next
            latest.hear { next }
        }
        override fun dragEnd() {
            moved?.let { next -> latest.commit { next } }
            moved = null
        }
    }

    Column(Modifier.weight(1f)) {
        Heading(title)
        Canvas(
            Modifier.fillMaxWidth().height(150.dp).background(Bar).onSizeChanged { view = it }.touch(touch)
                .semantics { contentDescription = title },
        ) {
            val p = points(shown)
            val base = size.height * 0.95f
            val line = Path().apply {
                moveTo(0f, base)
                lineTo(p[0].x, p[0].y)
                quadraticTo(p[0].x + (p[1].x - p[0].x) * 0.2f, p[1].y, p[1].x, p[1].y)
                lineTo(p[2].x, p[2].y)
                quadraticTo(p[2].x + (p[3].x - p[2].x) * 0.2f, base, p[3].x, base)
            }
            drawPath(line, color.copy(alpha = 0.25f))
            drawPath(line, color, style = Stroke(3.dp.toPx()))
            for (i in listOf(0, 1, 3)) drawCircle(Ink, 10.dp.toPx(), p[i])
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Knob(editor, attack, R.string.attack, ::seconds)
            Knob(editor, decay, R.string.decay, ::seconds)
            Knob(editor, sustain, R.string.sustain, ::percent)
            Knob(editor, release, R.string.release, ::seconds)
        }
    }
}

private fun percent(v: Float) = "${(v * 100).roundToInt()} %"
private fun hertz(v: Float) = if (v < 1000) "${v.roundToInt()} Hz" else "%.1f kHz".format(v / 1000)
private fun seconds(v: Float) = if (v < 1) "${(v * 1000).roundToInt()} ms" else "%.1f s".format(v)

/** Drag up or down to turn; double tap returns to the preset value. */
@Composable
private fun Knob(editor: Editor, param: P, name: Int, format: (Float) -> String) = Knob(editor, param, name, false, format)

@Composable
private fun Knob(editor: Editor, param: P, name: Int, steps: Boolean, format: (Float) -> String) {
    val value = editor.sound[param]
    val label = stringResource(name)
    val color = trackColor(editor.track.id)
    var shown by remember(value) { mutableFloatStateOf(value) }
    var start by remember { mutableFloatStateOf(0f) }
    var carry by remember { mutableFloatStateOf(0f) } // finger travel not yet turned into whole steps
    val stepPx = with(LocalDensity.current) { 60.dp.toPx() }
    val latest by rememberUpdatedState(editor)
    fun turn(to: Float) {
        shown = if (steps) to.roundToInt().toFloat() else to
        latest.hear { it.with(param, shown) }
    }
    fun commit() = latest.commit { it.with(param, shown) }
    val touch = object : Touch() {
        override fun doubleTap(at: Offset) { turn(param.preset); commit() }
        override fun dragStart(at: Offset) { start = param.position(shown) }
        override fun drag(total: Offset) = turn(param.value(start - total.y / 600f))
        override fun dragEnd() = commit()
        // two fingers: up or down, one step for every stretch of travel
        override fun transform(centre: Offset, pan: Offset, zoom: Float) {
            carry -= pan.y
            val steps = (carry / stepPx).toInt()
            if (steps == 0) return
            carry -= steps * stepPx
            turn(param.step(shown, steps))
        }
        override fun transformEnd() { carry = 0f; commit() }
    }
    fun nudge(n: Int) { turn(param.step(shown, n)); commit() }
    Column(Modifier.width(128.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepKey(R.drawable.ic_minus, stringResource(R.string.decrease, label)) { nudge(-1) }
            Canvas(
                Modifier.size(72.dp).touch(touch).semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(param.position(shown), 0f..1f)
                    setProgress { p -> turn(param.value(p)); commit(); true }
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

private fun DrawScope.dial(position: Float, color: androidx.compose.ui.graphics.Color) {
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
