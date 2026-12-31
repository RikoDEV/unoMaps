package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowTest {
    private fun at(north: Double, east: Double) =
        Point(52.0 + north / 111_320.0, 21.0 + east / (111_320.0 * kotlin.math.cos(Math.toRadians(52.0))))

    // 100 m north, then east.
    private val line = listOf(at(0.0, 0.0), at(100.0, 0.0), at(100.0, 100.0))

    @Test
    fun aimsFurtherAlongTheLine() {
        val (point, bearing) = ahead(line, at(20.0, 0.0), 10.0)!!
        assertEquals(30.0, distanceMetres(line[0], point), 0.5)
        assertEquals(0.0, bearing, 0.5)
    }

    @Test
    fun goesRoundTheCornerRatherThanPastIt() {
        val (point, bearing) = ahead(line, at(95.0, 0.0), 15.0)!!
        assertEquals(10.0, distanceMetres(line[1], point), 0.5)
        assertEquals(90.0, bearing, 0.5)
    }

    @Test
    fun stopsAtTheEndAndIgnoresAPointOffTheLine() {
        assertEquals(0.0, distanceMetres(line[2], ahead(line, at(100.0, 90.0), 50.0)!!.first), 0.5)
        assertNull(ahead(line, at(50.0, 60.0), 10.0))
        assertNull(ahead(emptyList(), at(0.0, 0.0), 10.0))
    }

    @Test
    fun onlyAStandingCarsWanderIsIgnored() {
        fun told(point: Point, speed: Double, bearing: Double? = 0.0) = CarNews(point.lat, point.lon, bearing, speed)
        val before = told(at(0.0, 0.0), 0.0)
        assert(told(at(2.0, 0.0), 0.5).wanders(before))
        assert(!told(at(4.0, 0.0), 0.0).wanders(before))
        assert(!told(at(2.0, 0.0), 3.0).wanders(before))
        assert(!told(at(2.0, 0.0), 0.0, bearing = 90.0).wanders(before))
    }

    @Test
    fun aCarThatStandsLooksTheSameAndOneThatCreepsDoesNot() {
        val car = Pose(52.0, 21.0, 359.99)
        assert(car.looksLike(Pose(52.0000001, 21.0000001, 0.01)))
        assert(!car.looksLike(Pose(52.000001, 21.0, 359.99)))
        assert(!car.looksLike(Pose(52.0, 21.0, 0.2)))
    }
}
