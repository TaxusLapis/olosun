package io.github.taxuslapis.olosun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

/** Distances between two nodes that are tried, in dp; [CURRENT_SPACING] is what the play panel has. */
private val spacings = listOf(62, 72, 81, 92, 105)
private const val CURRENT_SPACING = 92
private const val TAPS_EACH = 6 // per size and kind: node, edge, triangle

/** One tap: the size, whether it met the target and the milliseconds it took. */
data class Trial(val spacing: Int, val hit: Boolean, val millis: Long)

data class SizeScore(val spacing: Int, val percent: Int, val millis: Long)

fun scores(trials: List<Trial>) = trials.groupBy { it.spacing }.toSortedMap().map { (spacing, taps) ->
    // the median, so that one pause does not spoil a size
    SizeScore(spacing, (100f * taps.count { it.hit } / taps.size).roundToInt(), taps.map { it.millis }.sorted()[taps.size / 2])
}

/** The smallest size that is hit about as well as the best one: larger ones only cost notes on the screen. */
fun idealSpacing(scores: List<SizeScore>): Int {
    val best = scores.maxOf { it.percent }
    return scores.first { it.percent >= best - 6 }.spacing // 6: one miss in 18 taps
}

/** A full screen that asks for nodes, edges and triangles in lattices of several sizes. Silent. */
@Composable
fun SizeTest(close: () -> Unit) {
    // a size at a time, in a new order each run, so that practice does not favour one
    fun plan() = spacings.shuffled().flatMap { s -> List(3 * TAPS_EACH) { s to it % 3 + 1 }.shuffled() }
    var plan by remember { mutableStateOf(plan()) }
    val trials = remember { mutableStateListOf<Trial>() }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Ground).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextKey(stringResource(R.string.close), onClick = close)
            if (trials.size < plan.size) {
                val (spacing, corners) = plan[trials.size]
                Text(stringResource(R.string.size_test_task, trials.size + 1, plan.size), style = MaterialTheme.typography.titleMedium)
                Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.Bottom) {
                    Target(trials.size, spacing, corners) { hit, millis -> trials.add(Trial(spacing, hit, millis)) }
                }
            } else {
                val scores = scores(trials)
                Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    scores.forEach {
                        val now = if (it.spacing == CURRENT_SPACING) "  •" else ""
                        Text(stringResource(R.string.size_test_row, it.spacing, it.percent, it.millis / 1000f) + now, style = MaterialTheme.typography.titleMedium)
                    }
                    Text(stringResource(R.string.size_test_result, idealSpacing(scores), CURRENT_SPACING), style = MaterialTheme.typography.headlineSmall)
                    TextKey(stringResource(R.string.size_test_again)) { plan = plan(); trials.clear() }
                }
            }
        }
    }
}

/** One lattice with one marked target of [corners] nodes. */
@Composable
private fun Target(number: Int, spacing: Int, corners: Int, tapped: (Boolean, Long) -> Unit) {
    val pick = remember(number) { kotlin.random.Random.nextFloat() }
    val shownAt = remember(number) { android.os.SystemClock.uptimeMillis() }
    var target = emptyList<Node>() // chosen when drawing, which knows the width
    fun middleRow(height: Float, s: Float) = height / 2 + ROW * s / 2
    Canvas(
        Modifier.fillMaxWidth().height(400.dp).clipToBounds().pointerInput(number) {
            awaitEachGesture {
                val at = awaitFirstDown().position
                val s = spacing.dp.toPx()
                val hit = latticeHit((at.x - size.width / 2) / s, (middleRow(size.height.toFloat(), s) - at.y) / s)
                tapped(hit.toSet() == target.toSet(), android.os.SystemClock.uptimeMillis() - shownAt)
            }
        },
    ) {
        val s = spacing.dp.toPx()
        fun centre(n: Node) = Offset(size.width / 2 + n.x * s, middleRow(size.height, s) - n.y * s)
        val columns = (size.width / s).toInt() + 3
        val nodes = (-3..3).flatMap { b -> (-columns..columns).map { x -> Node(x - Math.floorDiv(b, 2), b) } }
        val radius = 0.27f * s
        fun seen(n: Node) = centre(n).let { it.x in radius..size.width - radius && it.y in radius..size.height - radius }
        // every shape of this kind that is whole on the screen
        val shapes = nodes.flatMap { n ->
            val right = Node(n.a + 1, n.b)
            val up = Node(n.a, n.b + 1)
            val down = Node(n.a + 1, n.b - 1)
            when (corners) {
                1 -> listOf(listOf(n))
                2 -> listOf(listOf(n, right), listOf(n, up), listOf(n, down))
                else -> listOf(listOf(n, right, up), listOf(n, right, down))
            }
        }.filter { it.all(::seen) }
        target = shapes[(pick * shapes.size).toInt()]
        for (n in nodes) {
            for (to in listOf(Node(n.a + 1, n.b), Node(n.a, n.b + 1), Node(n.a + 1, n.b - 1))) {
                drawLine(Line, centre(n), centre(to), 1.dp.toPx())
            }
        }
        if (corners == 3) {
            val (p, q, r) = target.map(::centre)
            drawPath(Path().apply { moveTo(p.x, p.y); lineTo(q.x, q.y); lineTo(r.x, r.y); close() }, Mark)
        }
        if (corners == 2) drawLine(Mark, centre(target[0]), centre(target[1]), 8.dp.toPx())
        for (n in nodes) drawCircle(if (corners == 1 && n == target[0]) Mark else Faint, radius, centre(n))
    }
}

private val Mark = Color(0xFFFF3D7F)
