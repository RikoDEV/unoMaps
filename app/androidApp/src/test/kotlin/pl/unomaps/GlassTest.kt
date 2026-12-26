package pl.unomaps

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class GlassTest {
    private val black = 0xFF000000.toInt()

    @Test
    fun `one colour stays as it is`() {
        val pixels = IntArray(12) { 0xFF336699.toInt() }
        val before = pixels.copyOf()
        blur(pixels, 4, 3, 2)
        assertArrayEquals(before, pixels)
    }

    @Test
    fun `a dot spreads evenly both ways`() {
        val pixels = IntArray(25) { black }.also { it[12] = 0xFF00FF00.toInt() }
        blur(pixels, 5, 5, 1)
        for (y in 0..4) for (x in 0..4) {
            assertEquals(if (x in 1..3 && y in 1..3) 0xFF001C00.toInt() else black, pixels[y * 5 + x])
        }
    }
}
