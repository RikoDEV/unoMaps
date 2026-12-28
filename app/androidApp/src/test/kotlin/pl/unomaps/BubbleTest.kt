package pl.unomaps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleTest {
    @Test
    fun isDroppedOnTheCrossOrBelowIt() {
        assertTrue(overBin(0f, 0f, 3f))
        assertTrue(overBin(-200f, 150f, 3f))
        assertFalse(overBin(0f, -400f, 3f))
        assertFalse(overBin(400f, 0f, 3f))
    }
}
