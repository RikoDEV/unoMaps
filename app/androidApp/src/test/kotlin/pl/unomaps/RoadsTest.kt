package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoadsTest {
    @Test
    fun decodesTheServersLines() {
        // 52.229700, 21.012200 then one step of +0.000100, -0.000200.
        fun encode(value: Int): String {
            var v = if (value < 0) (value shl 1).inv() else value shl 1
            val out = StringBuilder()
            while (v >= 32) {
                out.append(((32 or (v and 31)) + 63).toChar())
                v = v shr 5
            }
            return out.append((v + 63).toChar()).toString()
        }
        val points = decodePolyline(encode(52_229_700) + encode(21_012_200) + encode(100) + encode(-200))
        assertEquals(listOf(Point(52.2297, 21.0122), Point(52.2298, 21.012)), points)
    }

    @Test
    fun cutsLongRoutesIntoJoinedPieces() {
        val route = (0..100).map { Point(52.0 + it * 0.01, 21.0) } // about 111 km
        val cut = pieces(route, 40_000.0)
        assertEquals(3, cut.size)
        assertEquals(cut[0].last(), cut[1].first())
        assertEquals(route.last(), cut.last().last())
    }

    @Test
    fun findsTheRoadUnderTheCar() {
        val road = Road("motorway", 2, "road")
        val stretches = listOf(Stretch(listOf(Point(52.0, 21.0), Point(52.01, 21.0)), road))
        assertEquals(road, roadAt(stretches, Point(52.005, 21.0001)))
        assertNull(roadAt(stretches, Point(52.005, 21.002)))
    }

    @Test
    fun oneTrafficLightPerJunction() {
        val road = Road("primary", 10, "road")
        fun stretch(lat: Double, signal: Boolean) = Stretch(listOf(Point(lat - 0.001, 21.0), Point(lat, 21.0)), road, signal)
        val found = signals(listOf(stretch(52.0, true), stretch(52.0001, true), stretch(52.01, false), stretch(52.02, true)))
        assertEquals(listOf(Point(52.0, 21.0), Point(52.02, 21.0)), found)
    }

    @Test
    fun aNumberIsNotAStreetName() {
        fun street(names: String) = roadOf(org.json.JSONObject("{$names}")).street
        assertEquals(false, street(""))
        assertEquals(false, street(""""names":["719"]"""))
        assertEquals(false, street(""""names":["S7","E77"]"""))
        assertEquals(true, street(""""names":["719","Żwirki i Wigury"]"""))
    }

    @Test
    fun aReportIsPlacedOnItsRoad() {
        val road = listOf(Point(52.000, 21.0), Point(52.001, 21.0), Point(52.002, 21.0))
        // 14 m to the side: onto the road, level with where it was.
        val on = snapToRoad(Point(52.0005, 21.0002), road)
        assertEquals(21.0, on.lon, 1e-9)
        assertEquals(52.0005, on.lat, 1e-9)
        // Past the end of what was matched, not pulled back to it.
        assertEquals(52.0023, snapToRoad(Point(52.0023, 21.0001), road).lat, 1e-9)
        // Too far to be on it, or no road at all.
        assertEquals(21.001, snapToRoad(Point(52.0005, 21.001), road).lon, 1e-9)
        assertEquals(21.001, snapToRoad(Point(52.0005, 21.001), emptyList()).lon, 1e-9)
    }

    @Test
    fun theNameIsOfTheRoadHereNotOfTheStep() {
        val road = Road("residential", 0, "road")
        fun at(lat: Double) = listOf(Point(lat, 21.0), Point(lat + 0.01, 21.0))
        val roads = listOf(Stretch(at(52.0), road), Stretch(at(52.01), road, name = "Polna"))
        assertNull(nameAt(roads, Point(52.005, 21.0), "Polna"))
        assertEquals("Polna", nameAt(roads, Point(52.015, 21.0), "Leśna"))
        // Not known yet: the step's own is the best there is.
        assertEquals("Leśna", nameAt(emptyList(), Point(52.005, 21.0), "Leśna"))
        assertNull(nameAt(emptyList(), Point(52.005, 21.0), " "))
    }
}
