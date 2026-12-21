package io.github.taxuslapis.olosun

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** A node of the tone lattice: [a] steps of a fifth to the right, [b] major thirds up and to the right. */
data class Node(val a: Int, val b: Int) {
    /** Semitones above the node in the middle, not folded into an octave. */
    val semitones get() = 7 * a + 4 * b
    val x get() = a + b / 2f
    val y get() = b * ROW // upwards
}

/** Height of a row, with a distance of 1 between neighbours. */
val ROW = sqrt(3f) / 2

private const val NODE_REACH = 0.27f
private const val EDGE_REACH = 0.07f

/** What a finger at [x], [y] (y upwards) means: one node, the two ends of an edge or the three of a triangle. */
fun latticeHit(x: Float, y: Float): List<Node> {
    val b = y / ROW
    val a = x - b / 2
    val i = floor(a).toInt()
    val j = floor(b).toInt()
    // the rhombus around the point is cut into an upward (major) and a downward (minor) triangle
    val corners = if (a - i + b - j < 1) listOf(Node(i, j), Node(i + 1, j), Node(i, j + 1))
    else listOf(Node(i + 1, j), Node(i, j + 1), Node(i + 1, j + 1))
    corners.firstOrNull { hypot(x - it.x, y - it.y) < NODE_REACH }?.let { return listOf(it) }
    for ((p, q) in listOf(corners[0] to corners[1], corners[1] to corners[2], corners[2] to corners[0])) {
        // distance to the line through two neighbours, which are 1 apart
        val distance = kotlin.math.abs((q.x - p.x) * (y - p.y) - (q.y - p.y) * (x - p.x))
        if (distance < EDGE_REACH) return listOf(p, q)
    }
    return corners
}

/** Open strings from the lowest, as MIDI notes. */
val tunings: List<Pair<String, IntArray>> = listOf(
    "E A D G B E" to intArrayOf(40, 45, 50, 55, 59, 64),
    "Drop D" to intArrayOf(38, 45, 50, 55, 59, 64),
    "Eb Ab Db Gb Bb Eb" to intArrayOf(39, 44, 49, 54, 58, 63),
    "DADGAD" to intArrayOf(38, 45, 50, 55, 57, 62),
    "Open G" to intArrayOf(38, 43, 50, 55, 59, 62),
    "Open D" to intArrayOf(38, 45, 50, 54, 57, 62),
    "7 strings" to intArrayOf(35, 40, 45, 50, 55, 59, 64),
    "Bass 4" to intArrayOf(28, 33, 38, 43),
    "Bass 5" to intArrayOf(23, 28, 33, 38, 43),
)

const val WHITE_KEYS = 22 // three octaves and the C above

private val whiteSteps = intArrayOf(0, 2, 4, 5, 7, 9, 11)

fun whiteKey(index: Int) = index / 7 * 12 + whiteSteps[index % 7]

/** Black keys sit on the border after these white ones. */
fun hasBlackAfter(index: Int) = index < WHITE_KEYS - 1 && index % 7 != 2 && index % 7 != 6

const val BLACK_WIDTH = 0.6f // of a white key
const val BLACK_HEIGHT = 0.6f // of the keyboard

/** Semitones above the lowest C for a finger at [x] in white key widths and [y] from 0 (top) to 1, or null. */
fun keyboardHit(x: Float, y: Float): Int? {
    if (x < 0 || x >= WHITE_KEYS || y < 0 || y >= 1) return null
    if (y < BLACK_HEIGHT) {
        val border = (x + 0.5f).toInt() - 1 // the white key left of the nearest border
        if (border >= 0 && hasBlackAfter(border) && kotlin.math.abs(x - (border + 1)) < BLACK_WIDTH / 2) {
            return whiteKey(border) + 1
        }
    }
    return whiteKey(x.toInt())
}
