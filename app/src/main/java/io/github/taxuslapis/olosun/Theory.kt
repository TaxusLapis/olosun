package io.github.taxuslapis.olosun

import kotlin.math.abs
import kotlin.math.sqrt

// Music theory without any interface, after the Tonnetz plugin. A scale is a set of pitch classes as bits.

fun maskOf(vararg degrees: Int) = degrees.fold(0) { m, d -> m or (1 shl d) }

fun Int.has(pitchClass: Int) = this and (1 shl pitchClass.mod(12)) != 0

/** A scale relative to its root. */
data class MusicScale(val name: String, val mask: Int)

/** The 35 scales of Ableton Live 12, under their names there. */
val factoryScales: List<MusicScale> = listOf(
    "Major 0 2 4 5 7 9 11", "Minor 0 2 3 5 7 8 10", "Dorian 0 2 3 5 7 9 10", "Mixolydian 0 2 4 5 7 9 10",
    "Lydian 0 2 4 6 7 9 11", "Phrygian 0 1 3 5 7 8 10", "Locrian 0 1 3 5 6 8 10", "Whole Tone 0 2 4 6 8 10",
    "Half-whole Dim. 0 1 3 4 6 7 9 10", "Whole-half Dim. 0 2 3 5 6 8 9 11", "Minor Blues 0 3 5 6 7 10",
    "Minor Pentatonic 0 3 5 7 10", "Major Pentatonic 0 2 4 7 9", "Harmonic Minor 0 2 3 5 7 8 11",
    "Harmonic Major 0 2 4 5 7 8 11", "Dorian #4 0 2 3 6 7 9 10", "Phrygian Dominant 0 1 4 5 7 8 10",
    "Melodic Minor 0 2 3 5 7 9 11", "Lydian Augmented 0 2 4 6 8 9 11", "Lydian Dominant 0 2 4 6 7 9 10",
    "Super Locrian 0 1 3 4 6 8 10", "8-Tone Spanish 0 1 3 4 5 6 8 10", "Bhairav 0 1 4 5 7 8 11",
    "Hungarian Minor 0 2 3 6 7 8 11", "Hirajoshi 0 2 3 7 8", "In-Sen 0 1 5 7 10", "Iwato 0 1 5 6 10",
    "Kumoi 0 2 3 7 9", "Pelog Selisir 0 1 3 7 8", "Pelog Tembung 0 1 5 7 8", "Messiaen 3 0 2 3 4 6 7 8 10 11",
    "Messiaen 4 0 1 2 5 6 7 8 11", "Messiaen 5 0 1 5 6 7 11", "Messiaen 6 0 2 4 5 6 8 10 11",
    "Messiaen 7 0 1 2 3 5 6 7 8 9 11",
).map { line ->
    // the name ends where the degrees start: at " 0 "
    val at = line.indexOf(" 0 ")
    MusicScale(line.substring(0, at), maskOf(*line.substring(at + 1).split(' ').map(String::toInt).toIntArray()))
}

val MAJOR = factoryScales[0]
val MINOR = factoryScales[1]

private val letterPc = intArrayOf(0, 2, 4, 5, 7, 9, 11) // C D E F G A B
private val degreeLetter = intArrayOf(0, 1, 1, 2, 2, 3, 3, 4, 5, 5, 6, 6)

private fun wrapAccidental(semitones: Int) = semitones.mod(12).let { if (it > 6) it - 12 else it }

/** For every pitch class the letter it is written with (0 = C) and its sharps (+) or flats (-). */
class Spelling(val letter: IntArray, val accidental: IntArray) {
    fun name(pitch: Int, german: Boolean): String {
        val p = pitch.mod(12)
        val l = letter[p]
        val a = accidental[p]
        if (!german) return "CDEFGAB"[l] + (if (a > 0) "#" else "b").repeat(abs(a))
        if (l == 6 && a < 0) return if (a == -1) "B" else "Heses"
        val name = "CDEFGAH"[l].toString()
        return when {
            a > 0 -> name + "is".repeat(a)
            a < 0 -> name + (if (l == 2 || l == 5) "s" else "es") + "es".repeat(-a - 1) // Es and As
            else -> name
        }
    }

    /** With the octave as the piano roll counts it: C4 is MIDI note 60. */
    fun nameWithOctave(note: Int, german: Boolean): String {
        val natural = note - accidental[note.mod(12)] // the pitch of the plain letter
        return name(note, german) + (natural.floorDiv(12) - 1)
    }
}

private fun naturalLetter(pitchClass: Int) = letterPc.indexOf(pitchClass)

/** How the notes of [scale] on [root] are written: one letter each in seven-note scales. */
fun spell(root: Int, scale: Int): Spelling {
    val tonic = root.mod(12)
    val relative = scale or 1
    val heptatonic = relative.countOneBits() == 7
    val natural = naturalLetter(tonic)
    // a black key can be written with a flat or a sharp; the flat comes first and wins a tie
    val tonics = if (natural >= 0) listOf(natural) else listOf(naturalLetter((tonic + 1) % 12), naturalLetter((tonic + 11) % 12))
    val reference = if (relative.has(3) && !relative.has(4)) MINOR.mask else MAJOR.mask

    fun signature(letter: Int): Int {
        var step = 0
        return (0..11).filter { reference.has(it) }
            .sumOf { d -> abs(wrapAccidental((tonic + d) % 12 - letterPc[(letter + step++) % 7])) }
    }

    var best = Spelling(IntArray(12), IntArray(12))
    var bestScore = Int.MAX_VALUE
    for (first in tonics) {
        val s = Spelling(IntArray(12), IntArray(12))
        var score = signature(first) * 100
        var step = 0
        for (d in 0..11) {
            val p = (tonic + d) % 12
            val inScale = relative.has(d)
            val letter = if (inScale && heptatonic) (first + step++) % 7 else (first + degreeLetter[d]) % 7
            val accidental = wrapAccidental(p - letterPc[letter])
            s.letter[p] = letter
            s.accidental[p] = accidental
            if (inScale) score += if (abs(accidental) > 2) 10000 else abs(accidental)
        }
        if (score < bestScore) {
            best = s
            bestScore = score
        }
    }

    val used = (0..11).filter { relative.has(it) }.map { best.accidental[(tonic + it) % 12] }
    val preferFlat = used.count { it < 0 } > used.count { it > 0 }
    // notes outside the scale are written plainly; double signs are for scale notes only
    for (d in 0..11) {
        val p = (tonic + d) % 12
        val outside = !relative.has(d) && (naturalLetter(p) >= 0 || abs(best.accidental[p]) > 1)
        if (!outside && abs(best.accidental[p]) <= 2) continue
        val plain = naturalLetter(p)
        best.letter[p] = if (plain >= 0) plain else naturalLetter((p + if (preferFlat) 1 else 11) % 12)
        best.accidental[p] = if (plain >= 0) 0 else if (preferFlat) -1 else 1
    }
    return best
}

/** A major or minor triad. */
data class Triad(val root: Int, val minor: Boolean) {
    val mask get() = maskOf(root.mod(12), (root + if (minor) 3 else 4).mod(12), (root + 7).mod(12))
}

fun findTriads(sounding: Int): List<Triad> =
    (0..11).flatMap { r -> listOf(Triad(r, false), Triad(r, true)) }.filter { sounding and it.mask == it.mask }

fun chordName(t: Triad, s: Spelling, german: Boolean): String {
    val root = s.name(t.root, german)
    if (german) return if (t.minor) root.lowercase() + "-Moll" else "$root-Dur"
    return if (t.minor) root + "m" else root
}

private val numerals = arrayOf("I", "♭II", "II", "♭III", "III", "IV", "♯IV", "V", "♭VI", "VI", "♭VII", "VII")

fun romanNumeral(t: Triad, keyRoot: Int): String =
    numerals[(t.root - keyRoot).mod(12)].let { if (t.minor) it.lowercase() else it }

/** Major or minor on the root that fits the played notes best (Krumhansl-Kessler), or null for none. */
fun detectKey(histogram: FloatArray): Pair<Int, Boolean>? {
    val major = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    val minor = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    if (histogram.sum() <= 0f) return null
    fun correlation(profile: DoubleArray, root: Int): Double {
        val meanX = histogram.sum() / 12.0
        val meanY = profile.sum() / 12.0
        var num = 0.0
        var dx = 0.0
        var dy = 0.0
        for (i in 0..11) {
            val x = histogram[i] - meanX
            val y = profile[(i - root).mod(12)] - meanY
            num += x * y
            dx += x * x
            dy += y * y
        }
        return num / sqrt(dx * dy + 1e-12)
    }
    return (0..11).flatMap { listOf(it to false, it to true) }.maxBy { (root, isMinor) -> correlation(if (isMinor) minor else major, root) }
}

/** A scale typed as steps ("2-1-2…") or degrees ("0 2 3…"), or null. The root always belongs. */
fun parseFormula(text: String): Int? {
    val values = text.split(' ', ',', ';', '-').filter { it.isNotEmpty() }.map { t ->
        t.takeIf { it.length <= 2 }?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    }
    if (values.isEmpty()) return null
    if (values[0] == 0) return if (values.all { it <= 11 }) maskOf(*values.toIntArray()) else null
    var mask = 1
    var position = 0
    for ((i, step) in values.withIndex()) {
        position += step
        if (step < 1 || position > 12 || (position == 12 && i != values.lastIndex)) return null
        if (position < 12) mask = mask or (1 shl position)
    }
    return mask
}
