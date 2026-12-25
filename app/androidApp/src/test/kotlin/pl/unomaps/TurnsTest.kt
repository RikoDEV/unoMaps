package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ANSWER = """{"routes":[{"legs":[{"steps":[
 {"maneuver":{"type":"depart","location":[21.0,52.0]},"intersections":[{}]},
 {"maneuver":{"type":"off ramp","modifier":"slight right","location":[20.9149,52.1804]},
  "destinations":"S2, S7: Poznań, Gdańsk","exits":"12",
  "intersections":[{"classes":["motorway"],"lanes":[
   {"valid":false,"indications":["straight"]},{"valid":false,"indications":["straight"]},
   {"valid":true,"valid_indication":"slight right","indications":["slight right"]}]}]}
]}]}]}"""

class TurnsTest {
    private fun lanes(pattern: String) = pattern.map { Lane(listOf("straight"), it == 'x', null) }

    @Test
    fun readsLanesAndTheDirectionSign() {
        val turn = parseTurns(ANSWER).single()
        assertEquals("S2, S7", turn.roads)
        assertEquals("Poznań, Gdańsk", turn.places)
        assertEquals("12", turn.exit)
        assertEquals(listOf(false, false, true), turn.lanes.map { it.good })
        assertEquals("slight right", turn.lanes[2].arrow)
        assertTrue(turn.blueSign)
    }

    @Test
    fun findsTheTurnByWhereItIs() {
        val turns = parseTurns(ANSWER)
        assertEquals("off ramp", turnAt(turns, Point(52.18041, 20.91491))?.type)
        assertNull(turnAt(turns, Point(52.2, 20.9)))
    }

    @Test
    fun showsLanesEarlierOnMotorwaysAndAtSpeed() {
        val motorway = parseTurns(ANSWER).single()
        val street = motorway.copy(motorway = false, exit = null, type = "turn")
        assertEquals(2000.0, laneDistance(motorway, 50), 0.1)
        assertEquals(300.0, laneDistance(street, 30), 0.1)
        assertEquals(500.0, laneDistance(street, 90), 0.1)
    }

    @Test
    fun saysWhichLanes() {
        assertEquals("Use the right lane.", lanePhrase(lanes("..x"), polish = false))
        assertEquals("Zajmij dwa lewe pasy.", lanePhrase(lanes("xx."), polish = true))
        assertEquals("Zajmij prawy pas.", lanePhrase(lanes(".x"), polish = true))
        assertEquals("Zajmij środkowy pas.", lanePhrase(lanes(".x."), polish = true))
        assertNull(lanePhrase(lanes("xx"), polish = false))
        assertNull(lanePhrase(lanes("x.x"), polish = false))
        assertNull(lanePhrase(emptyList(), polish = false))
    }

    @Test
    fun aClosedRoadGivesNoTurns() {
        assertEquals(emptyList<Turn>(), parseTurns("""{"code":"NoRoute"}"""))
    }
}
