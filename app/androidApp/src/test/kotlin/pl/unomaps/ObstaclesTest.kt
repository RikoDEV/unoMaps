package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Section

class ObstaclesTest {
    // North along a meridian: 0.01 degrees is some 1112 m.
    private val line = (0..10).map { Point(52.0 + it * 0.01, 21.0) }
    private val steps = listOf(11_120.0 to 667.0)

    private fun heard(kind: String, lat: Double, bearing: Double? = null, confirmed: Boolean = true, end: Double? = null) =
        Heard("$kind$lat", kind, Point(lat, 21.0), bearing, confirmed, end?.let { Point(it, 21.0) })

    @Test
    fun onlyWhatStandsOnTheRouteAndFacesItsWayCounts() {
        val off = Heard("off", "crash", Point(52.05, 21.01), null, true)
        val found = obstacles(line, steps, listOf(heard("police", 52.05, bearing = 180.0), heard("crash", 52.02), off))
        assertEquals(listOf("crash"), found.found.map { it.heard.kind })
        assertEquals(2224.0, found.found.first().along, 20.0)
    }

    @Test
    fun speedCamerasForTheOtherDirectionCountOnlyWhenAskedFor() {
        val heard = listOf("camera", "red_light", "crash").map { heard(it, 52.05, bearing = 180.0) } +
            heard("camera", 52.07, bearing = 100.0)
        assertTrue(obstacles(line, steps, heard).found.isEmpty())
        assertEquals(listOf("camera52.05"), obstacles(line, steps, heard, camerasBoth = true).found.map { it.heard.id })
    }

    @Test
    fun aConfirmedJamCostsWhatItTakesBeyondTheRouter() {
        val jam = heard("jam", 52.02, end = 52.04)
        val found = obstacles(line, steps, listOf(jam))
        // 2224 m at 15 km/h is 534 s, of which the router allowed 133.
        assertEquals(400.0, found.delay(), 10.0)
        assertEquals(200.0, found.delay(found.jams.first().from + 1112), 10.0)
        assertEquals(0.0, found.delay(found.jams.first().to), 0.0)
        assertEquals(0.0, obstacles(line, steps, listOf(jam.copy(confirmed = false))).delay(), 0.0)
        // Said twice, it is still one queue.
        assertEquals(found.delay(), obstacles(line, steps, listOf(jam, jam.copy(id = "again"))).delay(), 1.0)
    }

    @Test
    fun onlyAnAgreedClosureAwayFromTheEndsIsGoneAround() {
        assertEquals(1, closures(line, listOf(heard("road_closed", 52.05))).size)
        assertTrue(closures(line, listOf(heard("road_closed", 52.05, confirmed = false))).isEmpty())
        assertTrue(closures(line, listOf(heard("road_closed", 52.001), heard("lane_blocked", 52.05))).isEmpty())
    }

    @Test
    fun slowTrafficAlongTheRouteCostsTimeOnceAndOnlyOnItsOwnSide() {
        val queue = Slow(listOf(Point(52.02, 21.0), Point(52.03, 21.0), Point(52.04, 21.0)), 15)
        assertEquals(400.0, obstacles(line, steps, emptyList(), listOf(queue)).delay(), 10.0)
        // The other carriageway, and a road nowhere near.
        assertEquals(0.0, obstacles(line, steps, emptyList(), listOf(queue.copy(line = queue.line.reversed()))).delay(), 0.0)
        val off = queue.copy(line = queue.line.map { Point(it.lat, 21.01) })
        assertEquals(0.0, obstacles(line, steps, emptyList(), listOf(off)).delay(), 0.0)
        // Reported as well, it is still one queue.
        val both = obstacles(line, steps, listOf(heard("jam", 52.02, end = 52.04)), listOf(queue))
        assertEquals(400.0, both.delay(), 10.0)
    }

    @Test
    fun theRouteIsPaintedWhereItIsSlowAtItsWorst() {
        val slow = Slow(listOf(Point(52.02, 21.0), Point(52.03, 21.0), Point(52.04, 21.0)), 30, 1)
        val still = Slow(listOf(Point(52.03, 21.0), Point(52.033, 21.0), Point(52.035, 21.0)), 0, 3)
        val parts = obstacles(line, steps, emptyList(), listOf(slow, still)).parts
        assertEquals(listOf(1, 3, 1), parts.map { it.level })
        assertEquals(2224.0, parts.first().from, 10.0)
        val cut = stretchOf(line, parts[1].from, parts[1].to)
        assertEquals(52.03, cut.first().lat, 0.0002)
        assertEquals(52.035, cut.last().lat, 0.0002)
    }

    @Test
    fun theBarIsCutAtStopsAndJams() {
        val cut = pieces(1000, listOf(500), listOf(200..700))
        assertEquals(listOf(200 to false, 300 to true, 200 to true, 300 to false), cut)
        assertEquals(1000, cut.sumOf { it.first })
    }

    private fun section(vararg at: Pair<Double, Double>) =
        Section("s", 90u, 5000.0, at.map { (lat, lon) -> Geo(lat, lon) })

    @Test
    fun sectionControlCountsFromWhereTheRouteJoinsIt() {
        // Its corners are kilometres apart, and it begins well before the route does.
        val on = measuredOn(line, listOf(section(51.97 to 21.0, 52.05 to 21.0))).single()
        assertEquals(0.0, on.from, 250.0)
        assertEquals(5560.0, on.to, 10.0)
        val whole = measuredOn(line, listOf(section(52.02 to 21.0, 52.05 to 21.0))).single()
        assertEquals(2224.0, whole.from, 10.0)
        assertEquals(5560.0, whole.to, 10.0)
    }

    @Test
    fun sectionControlOfAnotherWayIsNotTold() {
        val backwards = section(52.05 to 21.0, 52.02 to 21.0)
        val across = section(52.05 to 20.97, 52.05 to 21.03)
        val beside = section(52.02 to 21.01, 52.05 to 21.01)
        assertEquals(emptyList<Measured>(), measuredOn(line, listOf(backwards, across, beside)))
    }
}
