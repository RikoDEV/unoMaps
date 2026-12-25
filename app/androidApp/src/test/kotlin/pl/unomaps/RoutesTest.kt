package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class RoutesTest {
    private val straight = (0..10).map { Point(52.0 + it * 0.01, 21.0) }
    private val detour = (0..10).map { Point(52.0 + it * 0.01, 21.0 + 0.01 * (5 - kotlin.math.abs(5 - it))) }

    @Test
    fun labelsSitWhereRoutesDiffer() {
        assertEquals(detour[5], labelPoint(detour, listOf(straight)))
        assertEquals(straight[5], labelPoint(straight, emptyList()))
        assertNull(labelPoint(emptyList(), listOf(straight)))
    }

    @Test
    fun namesTheRoadThatCarriesMostOfTheWay() {
        assertEquals("S7", mainRoad(listOf("Main" to 800.0, "S7" to 600.0, null to 9000.0, "S7" to 400.0)))
        assertNull(mainRoad(listOf(null to 5.0, "" to 2.0)))
    }

    @Test
    fun tellsTheCurrentRouteFromAnother() {
        assertTrue(sameWay(straight.drop(3), straight))
        assertFalse(sameWay(detour, straight))
        assertFalse(sameWay(straight, emptyList()))
    }
}
