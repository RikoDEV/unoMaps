package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class RoutePlanTest {
    private val places = listOf("a", "b", "c")

    @Test
    fun `a waypoint is put back where it was let go`() {
        assertEquals(listOf("b", "c", "a"), moved(places, 0, 2))
        assertEquals(listOf("c", "a", "b"), moved(places, 2, 0))
        assertEquals(places, moved(places, 1, 1))
        assertEquals(places, moved(places, 1, 3))
    }
}
