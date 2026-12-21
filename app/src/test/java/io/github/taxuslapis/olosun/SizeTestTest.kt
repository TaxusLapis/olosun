package io.github.taxuslapis.olosun

import org.junit.Assert.assertEquals
import org.junit.Test

class SizeTestTest {
    @Test
    fun theSmallestSizeThatIsHitAboutAsWellAsTheBestWins() {
        fun taps(spacing: Int, hits: Int) = List(18) { Trial(spacing, it < hits, 500) }
        val scores = scores(taps(92, 18) + taps(62, 12) + taps(81, 17) + taps(72, 16))
        assertEquals(listOf(62, 72, 81, 92), scores.map { it.spacing })
        assertEquals(81, idealSpacing(scores))
    }
}
