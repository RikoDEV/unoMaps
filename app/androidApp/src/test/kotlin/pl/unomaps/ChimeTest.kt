package pl.unomaps

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChimeTest {
    /** How many beeps there are, and how long each lasts in milliseconds. */
    private fun beeps(samples: ShortArray): List<Int> {
        val loud = samples.toList().chunked(480) { ten -> ten.any { abs(it.toInt()) > 1_000 } }
        return loud.joinToString("") { if (it) "x" else " " }.split(' ').filter { it.isNotEmpty() }.map { it.length * 10 }
    }

    @Test
    fun beepsAreLongEnoughForBluetooth() {
        assertEquals(listOf(120, 120), beeps(chimeSamples(false)))
        assertEquals(listOf(150, 150, 150), beeps(chimeSamples(true)))
        assertEquals(chimeLength(true), chimeSamples(true).size / 48)
    }

    @Test
    fun startsAndEndsWithoutAClick() {
        for (severe in listOf(false, true)) chimeSamples(severe).let {
            assertTrue(abs(it.first().toInt()) < 100)
            assertTrue(abs(it.last().toInt()) < 1_000)
        }
    }
}
