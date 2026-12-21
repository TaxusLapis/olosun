package io.github.taxuslapis.olosun

// The chord path: the last chords, intervals and tones played, as sets of pitch classes. Where they
// lie on the lattice is worked out for the key that is set, so a change of key keeps the path.

const val MAX_PATH = 8

private val triadShapes = listOf(
    listOf(Node(0, 0), Node(1, 0), Node(0, 1)), // major
    listOf(Node(0, 0), Node(1, 0), Node(1, -1)), // minor
)
private val smallerShapes = listOf(
    listOf(Node(0, 0), Node(1, 0)), listOf(Node(0, 0), Node(0, 1)), listOf(Node(0, 0), Node(1, -1)),
    listOf(Node(0, 0)),
)

/** What enters the path when [sounding] is held: every triad in it, else the intervals with an edge, else the tones. */
fun pathEntries(sounding: Int): List<Int> {
    val triads = findTriads(sounding).map { it.mask }
    if (triads.isNotEmpty()) return triads
    val tones = (0..11).filter { sounding.has(it) }
    val pairs = tones.flatMap { p -> listOf(7, 4, 3).filter { sounding.has(p + it) }.map { maskOf(p, (p + it) % 12) } }
    return (pairs + tones.filter { p -> pairs.none { it.has(p) } }.map { maskOf(it) }).distinct()
}

/** An entry of the path: what sounded and, if it was tapped on the lattice, where in which key. */
data class Played(val mask: Int, val spot: List<Node>? = null, val keyRoot: Int = 0)

private fun maskAt(nodes: List<Node>, keyRoot: Int) = nodes.fold(0) { m, n -> m or maskOf((keyRoot + n.semitones).mod(12)) }

/** The path with [sounding] added at its end; the same thing twice in a row enters once. */
fun List<Played>.plusSounding(sounding: Int, spot: List<Node>? = null, keyRoot: Int = 0): List<Played> =
    pathEntries(sounding).fold(this) { path, entry ->
        if (path.lastOrNull()?.mask == entry) path
        else path + Played(entry, spot?.takeIf { maskAt(it, keyRoot) == entry }, keyRoot)
    }.takeLast(MAX_PATH)

/** For each path entry its nodes: where it was tapped, else as close to the one before as the lattice allows. */
fun layoutPath(path: List<Played>, keyRoot: Int): List<List<Node>> {
    var x = 0f
    var y = 0f
    return path.map { (mask, spot, spotKey) ->
        val places = (-3..3).flatMap { b -> (-6..6).flatMap { a -> (triadShapes + smallerShapes).map { shape -> shape.map { Node(a + it.a, b + it.b) } } } }
            .filter { nodes -> maskAt(nodes, keyRoot) == mask }
        val nearest = spot?.takeIf { spotKey == keyRoot } ?: places.minBy { nodes ->
            val dx = nodes.map { it.x }.average().toFloat() - x
            val dy = nodes.map { it.y }.average().toFloat() - y
            dx * dx + dy * dy
        }
        x = nearest.map { it.x }.average().toFloat()
        y = nearest.map { it.y }.average().toFloat()
        nearest
    }
}

/** How an entry reads under the lattice, with its step in the key for triads. */
fun describe(mask: Int, spelling: Spelling, keyRoot: Int, german: Boolean): String {
    findTriads(mask).firstOrNull { it.mask == mask }?.let {
        return chordName(it, spelling, german) + " " + romanNumeral(it, keyRoot)
    }
    val tones = (0..11).filter { mask.has(it) }
    if (tones.size == 1) return "♪" + spelling.name(tones[0], german)
    // the lower note of the interval first
    val (low, high) = tones.let { (p, q) -> if ((q - p) in listOf(3, 4, 7)) p to q else q to p }
    return spelling.name(low, german) + "–" + spelling.name(high, german)
}
