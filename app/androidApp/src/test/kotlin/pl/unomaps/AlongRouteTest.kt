package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlongRouteTest {
    /** East along a parallel, then north: about 6.8 km each way. */
    private val route = (0..100).map { Point(52.0, 21.0 + it * 0.001) } +
        (1..61).map { Point(52.0 + it * 0.001, 21.1) }

    @Test
    fun saysHowFarAlongAndHowFarOff() {
        val beside = onLine(route, Point(52.001, 21.05))
        assertEquals(3_420.0, beside.along, 40.0)
        assertEquals(111.0, beside.off, 3.0)
    }

    @Test
    fun keepsTheCornerAndDropsTheStraights() {
        val line = aheadLine(route, null)
        assertEquals(3, line.size)
        assertEquals(Point(52.0, 21.1), line[1])
    }

    @Test
    fun startsAtTheCarAndStopsFarEnoughAhead() {
        val line = aheadLine(route, Point(52.0, 21.02), ahead = 2_000.0)
        assertEquals(21.02, line.first().lon, 1e-9)
        assertEquals(2_000.0, distanceMetres(line.first(), line.last()), 80.0)
    }

    @Test
    fun neverGivesMorePointsThanAsked() {
        val wavy = (0..2_000).map { Point(52.0 + (it % 2) * 0.01, 21.0 + it * 0.001) }
        assertTrue(aheadLine(wavy, null, ahead = 1e9, points = 20).size <= 20)
    }

    @Test
    fun stopsAreKeptInTheOrderTheRoutePassesThem() {
        val near = Point(52.0, 21.02)
        val middle = Point(52.0, 21.06)
        val far = Point(52.03, 21.1)
        assertEquals(listOf(near, middle, far), insertStop(listOf(near, far), middle, route) { it })
        assertEquals(listOf(near, middle, far), insertStop(listOf(middle, far), near, route) { it })
        assertEquals(listOf(near, middle, far), insertStop(listOf(near, middle), far, route) { it })
    }

    @Test
    fun stationsAreThoseTheRoutePassesInDrivingOrder() {
        val last = Point(52.05, 21.1005)
        val first = Point(52.001, 21.03)
        val away = Point(52.004, 21.03)
        val found = stations(route, listOf(last, away, first), { false }) { it }
        assertEquals(listOf(first, last), found.map { it.place })
        assertEquals(distanceMetres(route[100], route.last()) + 4_790.0, found[0].fromEnd, 60.0)
    }

    @Test
    fun acrossAMotorwayOnlyTheDriversSideCounts() {
        // Going east, the south is on the right.
        val south = Point(51.999, 21.03)
        val north = Point(52.001, 21.03)
        assertTrue(onLine(route, south).right)
        assertEquals(listOf(south), stations(route, listOf(north, south), { true }) { it }.map { it.place })
    }

    private fun sight(kind: AheadKind, lon: Double, lat: Double = 52.0) = Sight(kind, Place("", "", Point(lat, lon)))

    @Test
    fun aTollPlazaCountsOnceAndOnlyWhereTheRouteGoesThroughIt() {
        val first = sight(AheadKind.Toll, 21.02)
        val nextLane = sight(AheadKind.Toll, 21.0205, 52.0001)
        val besideTheRoad = sight(AheadKind.Toll, 21.05, 52.001)
        val fuel = sight(AheadKind.Fuel, 21.04, 52.001)
        val placed = onRoute(route, listOf(fuel, besideTheRoad, nextLane, first)) { false }
        assertEquals(listOf(first, fuel), placed.map { it.place })
    }

    @Test
    fun showsTheNextOfEachKindStillAhead() {
        val seen = listOf(sight(AheadKind.Fuel, 21.01), sight(AheadKind.Rest, 21.03), sight(AheadKind.Fuel, 21.05))
        val placed = onRoute(route, seen) { false }
        val whole = route.zipWithNext().sumOf { (a, b) -> distanceMetres(a, b) }
        // Two kilometres in, the first station is behind.
        val coming = upcoming(placed, whole - 2_000)
        assertEquals(listOf(AheadKind.Rest, AheadKind.Fuel), coming.map { it.kind })
        assertEquals(1_420.0, coming[1].far, 40.0)
    }

    @Test
    fun tellsStationsRestAreasAndGatesApart() {
        val seen = parseAhead(
            """{"elements":[{"lat":52.0,"lon":21.0,"tags":{"barrier":"toll_booth"}},
               {"center":{"lat":52.1,"lon":21.1},"tags":{"highway":"rest_area","name":"MOP Zachód"}},
               {"lat":52.2,"lon":21.2,"tags":{"amenity":"fuel","brand":"Orlen"}}]}""",
        ) { it.name }
        assertEquals(listOf(AheadKind.Toll, AheadKind.Rest, AheadKind.Fuel), seen.map { it.kind })
        assertEquals(listOf("Toll", "MOP Zachód", "Orlen"), seen.map { it.place.name })
    }

    @Test(expected = IllegalStateException::class)
    fun aQueryThatRanOutOfTimeIsNotAnEmptyRoad() {
        parseAhead("""{"elements":[],"remark":"runtime error: Query timed out"}""") { it.name }
    }
}
