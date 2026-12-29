package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class RoadTapTest {
    private val area = parseArea(
        """{"markers":[
            {"id":"a","kind":"road_closed","lat":52.0,"lon":21.0,"confirmed":true,"end":[52.0,21.02]},
            {"id":"b","kind":"ice","lat":52.1,"lon":21.0,"confirmed":false}],
          "cameras":[{"id":"c","lat":52.1001,"lon":21.0,"limit":70}],
          "sections":[{"id":"s","limit":90,"length":3200,"shape":[[52.2,21.0],[52.2,21.05]]}]}""",
    )

    @Test
    fun `a closed stretch says so along all of it`() {
        val told = factsAt(Point(52.0001, 21.01), 30.0, area, emptyList()).single() as RoadFact.Told
        assertEquals("road_closed", told.kind)
        assertEquals(true, told.confirmed)
        assertEquals(1370.0, told.metres!!, 10.0)
    }

    @Test
    fun `section control gives its limit and length`() {
        assertEquals(listOf(RoadFact.Control(90, 3200.0)), factsAt(Point(52.2001, 21.02), 30.0, area, emptyList()))
    }

    @Test
    fun `what a card already warns of is not told again`() {
        val camera = area.spots.single { it.id == "c" }
        assertEquals(
            listOf(RoadFact.Told("ice", 1, false, null, null)),
            factsAt(Point(52.1, 21.0), 30.0, area, emptyList(), warned = camera),
        )
    }

    @Test
    fun `everything under the finger is told and nothing beyond it`() {
        assertEquals(
            listOf(RoadFact.Told("ice", 1, false, null, null), RoadFact.Told("camera", 1, true, 70, null)),
            factsAt(Point(52.1, 21.0), 30.0, area, emptyList()),
        )
        assertEquals(emptyList<RoadFact>(), factsAt(Point(52.05, 21.0), 30.0, area, emptyList()))
    }

    @Test
    fun `of two directions the side tapped is meant`() {
        val east = listOf(Point(52.3, 21.0), Point(52.3, 21.01))
        val traffic = listOf(Congestion(3, east, 5), Congestion(0, east.reversed(), 60))
        // Driving on the right, eastbound is the southern side.
        assertEquals(listOf(RoadFact.Flow(3, 5)), factsAt(Point(52.29995, 21.005), 30.0, area, traffic))
        assertEquals(listOf(RoadFact.Flow(0, 60)), factsAt(Point(52.30005, 21.005), 30.0, area, traffic))
    }
}
