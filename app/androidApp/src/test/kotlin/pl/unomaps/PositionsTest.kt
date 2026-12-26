package pl.unomaps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionsTest {
    @Test
    fun onlyAFixNearEnoughTellsTheRoad() {
        assertTrue(precise(5f))
        assertTrue(precise(VAGUE))
        assertFalse(precise(66f))
        // Not every source says how good it is.
        assertTrue(precise(null))
    }
}
