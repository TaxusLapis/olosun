package io.github.taxuslapis.olosun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

private val Pressed = Color(0xFFFF3D7F)
private val PathColor = Color(0xFFA98BFF)

/** The colour of a pitch class; a step of a fifth is a small step round the colour wheel. */
fun pitchColor(pitch: Int) = Color.hsv((pitch * 7).mod(12) * 30f, 0.55f, 0.95f)

/** What every playing surface needs to draw and name its notes. */
private class Look(
    val root: Int, val scale: Int, val spelling: Spelling, val german: Boolean, val sounding: Set<Int>,
    val measurer: TextMeasurer, val style: TextStyle,
) {
    fun inScale(pitch: Int) = scale.has(pitch - root)
    fun name(pitch: Int) = spelling.name(pitch, german)
    fun nameWithOctave(pitch: Int) = spelling.nameWithOctave(pitch, german)
    fun fill(pitch: Int, plain: Color) =
        if (pitch in sounding) Pressed else if (inScale(pitch)) pitchColor(pitch) else plain

    fun DrawScope.label(text: String, centre: Offset, color: Color) {
        val measured = measurer.measure(text, style.copy(color = color))
        drawText(measured, topLeft = centre - Offset(measured.size.width / 2f, measured.size.height / 2f))
    }
}

/** Every finger holds the notes under it and takes the new ones where it slides to. */
private fun Modifier.playable(daw: Daw, velocity: () -> Float, notesAt: (Offset, Size) -> List<Int>): Modifier = composed {
    val at by rememberUpdatedState(notesAt)
    val strength by rememberUpdatedState(velocity)
    pointerInput(daw) {
        val fingers = HashMap<PointerId, List<Int>>()
        try {
            awaitPointerEventScope {
                while (true) {
                    for (change in awaitPointerEvent().changes) {
                        val old = fingers[change.id].orEmpty()
                        val notes = if (!change.pressed) emptyList()
                        else at(change.position, Size(size.width.toFloat(), size.height.toFloat()))
                        if (notes != old) daw.finger(old, notes, strength())
                        if (change.pressed) fingers[change.id] = notes else fingers.remove(change.id)
                        change.consume()
                    }
                }
            }
        } finally {
            // the surface went away under the fingers
            fingers.values.forEach { daw.finger(it, emptyList(), 0f) }
        }
    }
}

private val views = listOf(R.string.lattice, R.string.keyboard, R.string.fretboard, R.string.pads)

@Composable
fun PlayPanel(daw: Daw, modifier: Modifier = Modifier) {
    var view by rememberSaveable { mutableIntStateOf(0) }
    var octave by rememberSaveable { mutableIntStateOf(4) }
    var velocity by rememberSaveable { mutableIntStateOf(100) }
    var realPitches by rememberSaveable { mutableStateOf(false) }
    var tuning by rememberSaveable { mutableIntStateOf(0) }
    var tuningMenu by remember { mutableStateOf(false) }
    var sizeTest by remember { mutableStateOf(false) }
    if (sizeTest) SizeTest { sizeTest = false }
    val track = daw.song.track(daw.trackId)
    // a drum track is played on pads
    val shown = if (track?.kind == Kind.DRUMS) 3 else view

    val notes = stringArrayResource(R.array.note_names)
    val drumNames = stringArrayResource(R.array.drum_names)
    val look = Look(
        daw.song.keyRoot, daw.song.scale.mask, spell(daw.song.keyRoot, daw.song.scale.mask), notes.last() == "H",
        daw.sounding, rememberTextMeasurer(), MaterialTheme.typography.titleSmall,
    )
    val strength = { velocity / 127f }
    // a chord builds up finger by finger; only what stands for a moment enters the path
    LaunchedEffect(daw.sounding) {
        delay(60)
        daw.enterPath()
    }
    val label = stringResource(views[shown])

    Column(modifier.background(Ground)) {
        Row(
            Modifier.fillMaxWidth().background(Bar).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            views.forEachIndexed { i, name -> TextKey(stringResource(name), on = shown == i) { view = i } }
            TextKey(stringResource(R.string.hold), Modifier.padding(start = 16.dp), on = daw.hold) { daw.toggleHold() }
            TextKey(stringResource(R.string.steps), on = daw.stepEntry) { daw.toggleStepEntry() }
            Text(stringResource(R.string.strength, velocity), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleSmall)
            Slider(velocity.toFloat(), { velocity = it.roundToInt() }, Modifier.width(160.dp), valueRange = 1f..127f)
            if (shown != 2 && !(shown == 3 && track?.kind == Kind.DRUMS)) {
                IconKey(R.drawable.ic_minus, stringResource(R.string.octave_down), octave > 1) { octave-- }
                Text(look.nameWithOctave(12 * (octave + 1) + daw.song.keyRoot), style = MaterialTheme.typography.titleSmall)
                IconKey(R.drawable.ic_plus, stringResource(R.string.octave_up), octave < 7) { octave++ }
            }
            if (shown == 0) {
                TextKey(stringResource(if (realPitches) R.string.real_pitches else R.string.from_root)) { realPitches = !realPitches }
                TextKey(stringResource(R.string.size_test)) { daw.releaseAll(); sizeTest = true }
            }
            if (shown == 2) {
                Box {
                    TextKey(tunings[tuning].first) { tuningMenu = true }
                    DropdownMenu(expanded = tuningMenu, onDismissRequest = { tuningMenu = false }) {
                        tunings.forEachIndexed { i, (name, _) ->
                            DropdownMenuItem(text = { Text(name) }, onClick = { daw.releaseAll(); tuning = i; tuningMenu = false })
                        }
                    }
                }
            }
        }
        if (daw.stepEntry) Sequence(daw, look, drumNames.takeIf { track?.kind == Kind.DRUMS })
        val surface = Modifier.weight(1f).fillMaxWidth().clipToBounds().semantics { contentDescription = label }
        val base = 12 * (octave + 1)
        when (shown) {
            0 -> Lattice(daw, look, base + daw.song.keyRoot, realPitches, strength, surface)
            1 -> Keyboard(daw, look, base, strength, surface)
            2 -> Fretboard(daw, look, tunings[tuning].second, strength, surface)
            else -> Pads(daw, look, track?.kind == Kind.DRUMS, drumNames, base, strength, surface)
        }
        // there even while empty: a lattice that shrinks under the finger makes it miss
        if (shown == 0) PathStrip(daw, look)
    }
}

@Composable
private fun PathStrip(daw: Daw, look: Look) {
    Row(
        Modifier.fillMaxWidth().background(Bar).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        daw.path.forEachIndexed { i, (mask) ->
            Text("${i + 1}  ${describe(mask, look.spelling, look.root, look.german)}", style = MaterialTheme.typography.titleSmall)
        }
        // the same height with and without the key
        if (daw.path.isEmpty()) Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterStart) {
            Text(stringResource(R.string.path_empty), color = Dim, style = MaterialTheme.typography.titleSmall)
        } else TextKey(stringResource(R.string.clear_path)) { daw.clearPath() }
    }
}

private val stepLengths = listOf(
    SIXTEENTH to "1/16", PPQ / 2 to "1/8", PPQ * 3 / 4 to "3/16", PPQ to "1/4", PPQ * 3 / 2 to "3/8",
    PPQ * 2 to "1/2", PPQ * 3 to "3/4", BAR to "1/1", 2 * BAR to "2/1",
)

/** The steps of the sequencer in a row; the framed one takes the next entry. */
@Composable
private fun Sequence(daw: Daw, look: Look, drumNames: Array<String>?) {
    var lengths by remember { mutableStateOf(false) }
    val steps = daw.song.steps
    val mark = daw.stepMark.coerceIn(0, steps.size)
    fun lengthName(ticks: Int) = stepLengths.firstOrNull { it.first == ticks }?.second ?: "${ticks / SIXTEENTH}/16"
    Row(
        Modifier.fillMaxWidth().background(RowLight).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            steps.forEachIndexed { i, step ->
                val names = if (step.notes.isEmpty()) "–" else step.notes.joinToString(" ") { drumNames?.getOrNull(drumKeys.indexOf(it)) ?: look.name(it) }
                TextKey("$names  ${lengthName(step.length)}", on = i == mark) { daw.stepMark = i }
            }
            TextKey("+", on = mark == steps.size) { daw.stepMark = steps.size }
        }
        Box {
            TextKey(lengthName(if (mark < steps.size) steps[mark].length else daw.stepLength)) { lengths = true }
            DropdownMenu(expanded = lengths, onDismissRequest = { lengths = false }) {
                stepLengths.forEach { (ticks, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { daw.chooseStepLength(ticks); lengths = false })
                }
            }
        }
        TextKey(stringResource(R.string.rest)) { daw.putStep(Step(emptyList(), daw.stepLength)) }
        TextKey(stringResource(R.string.remove)) { daw.removeStep() }
        TextKey(stringResource(R.string.clear_steps)) { daw.clearSteps() }
        TextKey(stringResource(R.string.to_clip), on = steps.any { it.notes.isNotEmpty() }) { daw.stepsToClip() }
    }
}

@Composable
private fun Lattice(daw: Daw, look: Look, base: Int, realPitches: Boolean, velocity: () -> Float, modifier: Modifier) {
    fun pitch(node: Node) =
        base + if (realPitches) node.semitones else (look.root + node.semitones).mod(12) - look.root
    // four rows fill the panel, 92 dp apart: what the size test found best
    fun spacing(height: Float) = height / (4 * ROW)
    // row 0 lies half a row below the middle: one row under it, two above
    fun middleRow(height: Float) = height / 2 + ROW * spacing(height) / 2
    Canvas(
        modifier.playable(daw, velocity) { at, size ->
            val s = spacing(size.height.toFloat())
            latticeHit((at.x - size.width / 2) / s, (middleRow(size.height.toFloat()) - at.y) / s)
                .also { daw.tapped = it }
                .map(::pitch).filter { it in 0..127 }.distinct()
        },
    ) {
        val s = spacing(size.height)
        fun centre(n: Node) = Offset(size.width / 2 + n.x * s, middleRow(size.height) - n.y * s)
        val rows = (size.height / (2 * ROW * s)).toInt()
        val columns = ceil(size.width / (2 * s)).toInt()
        val nodes = (-rows..rows).flatMap { b -> (-columns..columns).map { x -> Node(x - Math.floorDiv(b, 2), b) } }
        for (n in nodes) {
            // the triangle above and the one below the edge to the right
            for (third in listOf(Node(n.a, n.b + 1), Node(n.a + 1, n.b - 1))) {
                val chord = listOf(n, Node(n.a + 1, n.b), third).map(::pitch)
                val path = Path().apply {
                    listOf(n, Node(n.a + 1, n.b), third).map(::centre).forEachIndexed { i, p ->
                        if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                    }
                    close()
                }
                if (chord.all { it in look.sounding }) drawPath(path, Pressed.copy(alpha = 0.45f))
                else if (chord.all(look::inScale)) drawPath(path, RowLight)
            }
            for (to in listOf(Node(n.a + 1, n.b), Node(n.a, n.b + 1), Node(n.a + 1, n.b - 1))) {
                drawLine(Line, centre(n), centre(to), 1.dp.toPx())
            }
        }
        val places = layoutPath(daw.path, look.root)
        places.forEachIndexed { i, shape ->
            val corners = shape.map(::centre)
            val outline = Path().apply {
                corners.forEachIndexed { k, p -> if (k == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
                close()
            }
            drawPath(outline, if (i == places.lastIndex) Ink else PathColor, style = Stroke(3.dp.toPx()))
        }
        fun middle(shape: List<Node>) = shape.map(::centre).reduce(Offset::plus) / shape.size.toFloat()
        places.map(::middle).zipWithNext { from, to -> drawLine(PathColor, from, to, 2.dp.toPx()) }
        val radius = 0.27f * s
        for (n in nodes) {
            val note = pitch(n)
            val at = centre(n)
            drawCircle(look.fill(note, Faint), radius, at)
            if (note.mod(12) == look.root) {
                drawCircle(Ink, radius, at, style = Stroke(2.dp.toPx()))
            }
            val dark = note in look.sounding || look.inScale(note)
            with(look) { label(name(note), at, if (dark) Bar else Ink) }
        }
        // numbers last, on top; the same chord in the same place shows all of them
        places.withIndex().groupBy({ it.value }, { it.index + 1 }).forEach { (shape, numbers) ->
            val at = middle(shape) + if (shape.size == 1) Offset(radius, -radius) else Offset.Zero
            drawCircle(PathColor, 11.dp.toPx(), at)
            with(look) { label(numbers.joinToString("·"), at, Bar) }
        }
    }
}

@Composable
private fun Keyboard(daw: Daw, look: Look, base: Int, velocity: () -> Float, modifier: Modifier) {
    Canvas(
        modifier.playable(daw, velocity) { at, size ->
            listOfNotNull(keyboardHit(at.x / size.width * WHITE_KEYS, at.y / size.height)?.let { base + it }?.takeIf { it <= 127 })
        },
    ) {
        val width = size.width / WHITE_KEYS
        fun mark(note: Int, centre: Offset) {
            if (look.inScale(note)) drawCircle(pitchColor(note), 14.dp.toPx(), centre)
            val text = if (note.mod(12) == look.root) look.nameWithOctave(note) else look.name(note)
            with(look) { label(text, centre, if (inScale(note) || note in sounding) Bar else Dim) }
        }
        for (i in 0 until WHITE_KEYS) {
            val note = base + whiteKey(i)
            drawRect(if (note in look.sounding) Pressed else Ink, Offset(i * width + 1, 0f), Size(width - 2, size.height))
            mark(note, Offset((i + 0.5f) * width, size.height - 28.dp.toPx()))
        }
        for (i in 0 until WHITE_KEYS) {
            if (!hasBlackAfter(i)) continue
            val note = base + whiteKey(i) + 1
            val left = (i + 1 - BLACK_WIDTH / 2) * width
            drawRect(if (note in look.sounding) Pressed else Bar, Offset(left, 0f), Size(BLACK_WIDTH * width, BLACK_HEIGHT * size.height))
            val centre = Offset((i + 1) * width, BLACK_HEIGHT * size.height - 24.dp.toPx())
            if (look.inScale(note)) mark(note, centre) else with(look) { label(name(note), centre, Dim) }
        }
    }
}

private const val FRETS = 16 // the open string and 15 frets

@Composable
private fun Fretboard(daw: Daw, look: Look, tuning: IntArray, velocity: () -> Float, modifier: Modifier) {
    Canvas(
        modifier.playable(daw, velocity) { at, size ->
            val fret = (at.x / size.width * FRETS).toInt()
            val string = tuning.size - 1 - (at.y / size.height * tuning.size).toInt() // the highest string on top
            if (at.x < 0 || at.y < 0 || fret >= FRETS || string !in tuning.indices) emptyList()
            else listOf(tuning[string] + fret)
        },
    ) {
        val width = size.width / FRETS
        val height = size.height / tuning.size
        drawRect(Bar, size = Size(width, size.height))
        for (fret in listOf(3, 5, 7, 9, 12, 15)) drawRect(RowLight, Offset(fret * width, 0f), Size(width, size.height))
        for (fret in 1..FRETS) drawLine(Line, Offset(fret * width, 0f), Offset(fret * width, size.height), if (fret == 1) 6.dp.toPx() else 2.dp.toPx())
        for (string in tuning.indices) {
            val y = (tuning.size - 1 - string + 0.5f) * height
            drawLine(Dim, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            for (fret in 0 until FRETS) {
                val note = tuning[string] + fret
                val centre = Offset((fret + 0.5f) * width, y)
                val lit = note in look.sounding || look.inScale(note)
                if (lit) drawCircle(look.fill(note, Faint), minOf(width, height) * 0.4f, centre)
                if (lit) with(look) { label(name(note), centre, Bar) }
            }
        }
    }
}

@Composable
private fun Pads(
    daw: Daw, look: Look, drums: Boolean, drumNames: Array<String>, base: Int, velocity: () -> Float, modifier: Modifier,
) {
    // bottom left first: the kick there on a drum track, else sixteen semitones from C
    val keys = if (drums) drumKeys.reversed() else List(16) { base + it }.filter { it <= 127 }
    val columns = if (drums) 5 else 8
    val rows = 2
    Canvas(
        modifier.playable(daw, velocity) { at, size ->
            val column = (at.x / size.width * columns).toInt()
            val row = rows - 1 - (at.y / size.height * rows).toInt()
            if (at.x < 0 || at.y < 0 || column >= columns || row < 0) emptyList()
            else listOfNotNull(keys.getOrNull(row * columns + column))
        },
    ) {
        val width = size.width / columns
        val height = size.height / rows
        val gap = 4.dp.toPx()
        keys.forEachIndexed { i, note ->
            val at = Offset((i % columns) * width, (rows - 1 - i / columns) * height)
            val color = when {
                note in look.sounding -> Pressed
                drums || !look.inScale(note) -> Faint
                else -> pitchColor(note)
            }
            drawRect(color, at + Offset(gap, gap), Size(width - 2 * gap, height - 2 * gap))
            val text = if (drums) drumNames[drumKeys.indexOf(note)] else look.nameWithOctave(note)
            with(look) { label(text, at + Offset(width / 2, height / 2), if (color == Faint) Ink else Bar) }
        }
    }
}
