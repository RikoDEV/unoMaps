package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CruiseTest {
    private val start = Point(52.0, 21.0)
    private fun north(metres: Int) = Point(52.0 + metres / 111_320.0, 21.0)

    @Test
    fun keepsOnlyTheRecentWay() {
        assertEquals(listOf(start), extend(emptyList(), start))
        assertEquals(listOf(start), extend(listOf(start), north(3)))
        assertEquals(listOf(start, north(20)), extend(listOf(start), north(20)))
        assertEquals(listOf(north(900)), extend(listOf(start), north(900)))
        assertEquals(10, (1..30).fold(emptyList<Point>()) { trail, i -> extend(trail, north(i * 20)) }.size)
    }

    @Test
    fun knowsWhichWayItIsGoing() {
        assertEquals(0.0, heading(start, north(100)), 0.1)
        assertEquals(180.0, heading(north(100), start), 0.1)
        assertEquals(90.0, heading(start, Point(52.0, 21.001)), 0.1)
        assertEquals(270.0, heading(start, Point(52.0, 20.999)), 0.1)
    }

    @Test
    fun asksFromTheVeryFirstPoint() {
        assertEquals(listOf(start, start), asking(listOf(start), null))
        val (behind, now) = asking(listOf(start), 90.0)
        assertEquals(start, now)
        assertEquals(15.0, distanceMetres(behind, now), 0.2)
        assertEquals(90.0, heading(behind, now), 0.5)
        assertEquals(listOf(start, north(20)), asking(listOf(start, north(20)), 0.0))
    }

    @Test
    fun asksSoonerOffTheKnownRoad() {
        val known = Matched(50, Road("tertiary", 5, "road"), null, listOf(start, north(100)))
        assertEquals(30.0, askEvery(known, north(60)), 0.0)
        // On past the end of what was matched, and as far aside as a position strays.
        assertEquals(30.0, askEvery(known, north(125)), 0.0)
        assertEquals(30.0, askEvery(known, Point(north(60).lat, 21.0001)), 0.0)
        assertEquals(8.0, askEvery(known, Point(north(60).lat, 21.0003)), 0.0)
        assertEquals(8.0, askEvery(null, start), 0.0)
        assertEquals(8.0, askEvery(known.copy(line = emptyList()), start), 0.0)
    }

    @Test
    fun readsTheRoadOfTheNewestPoint() {
        val answer = """{"edges":[
            {"speed_limit":70,"road_class":"primary","density":9,"use":"road","names":["Aleja"]},
            {"speed_limit":100,"road_class":"trunk","density":2,"use":"road","names":["S7"]}],
            "matched_points":[{"edge_index":0,"type":"matched"},
                              {"edge_index":1,"type":"matched","distance_from_trace_point":4.0}]}"""
        assertEquals(Matched(100, Road("trunk", 2, "road"), "S7", sign = RoadSign("S7", Plate.White)), parseMatch(answer))
    }

    @Test
    fun saysNothingWhenItDoesNotKnow() {
        fun answer(edge: String, away: Int) = """{"edges":[$edge],
            "matched_points":[{"edge_index":0,"type":"matched","distance_from_trace_point":$away}]}"""
        val unsigned = """{"speed_limit":"unlimited","road_class":"residential","density":3,"use":"road"}"""
        assertEquals(Matched(null, Road("residential", 3, "road"), null), parseMatch(answer(unsigned, 2)))
        assertNull(parseMatch(answer(unsigned, 80)))
        assertNull(parseMatch("""{"edges":[],"matched_points":[{"type":"unmatched"}]}"""))
        assertNull(parseMatch("{}"))
    }
}
