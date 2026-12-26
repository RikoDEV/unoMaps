package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalRouterTest {
    private val warsaw = Box(52.0, 20.7, 52.5, 21.4)
    private val lodz = Box(51.6, 19.2, 52.5, 20.7)
    private val centre = Point(52.23, 21.01)

    @Test
    fun `a drive well inside an area is the phone's`() {
        assertTrue(coversDrive(listOf(warsaw), listOf(centre, Point(52.17, 20.97))))
    }

    @Test
    fun `a drive needs room around it`() {
        // Both ends inside, one of them by the very edge.
        assertFalse(coversDrive(listOf(warsaw), listOf(centre, Point(52.23, 21.39))))
    }

    @Test
    fun `areas side by side count as one, a gap does not`() {
        val drive = listOf(centre, Point(52.1, 20.0))
        assertTrue(coversDrive(listOf(warsaw, lodz), drive))
        assertFalse(coversDrive(listOf(warsaw, lodz.copy(east = 20.4)), drive))
        assertFalse(coversDrive(listOf(warsaw), drive))
    }

    @Test
    fun `without areas or points the server is asked`() {
        assertFalse(coversDrive(emptyList(), listOf(centre, centre)))
        assertFalse(coversDrive(listOf(warsaw), emptyList()))
        assertFalse(coversPoints(listOf(warsaw), emptyList()))
        assertFalse(coversPoints(listOf(warsaw), listOf(centre, Point(52.6, 21.0))))
        assertTrue(coversPoints(listOf(warsaw), listOf(centre)))
    }

    @Test
    fun `the points of both questions are read`() {
        assertEquals(listOf(centre), pointsIn(matchRequest(listOf(centre)), "shape"))
        assertEquals(listOf(centre), pointsIn("""{"locations":[{"lat":52.23,"lon":21.01,"type":"break"}]}""", "locations"))
        assertEquals(emptyList<Point>(), pointsIn("nonsense", "shape"))
    }
}
