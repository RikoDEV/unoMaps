package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class CompassTest {
    @Test
    fun shownOnlyWhenTurnedOrTilted() {
        assertEquals(false, turned(0.0, 0.0))
        assertEquals(false, turned(359.9, 0.0))
        assertEquals(false, turned(-0.2, 0.0))
        assertEquals(true, turned(-30.0, 0.0))
        assertEquals(true, turned(180.0, 0.0))
        assertEquals(true, turned(0.0, 45.0))
    }
}
