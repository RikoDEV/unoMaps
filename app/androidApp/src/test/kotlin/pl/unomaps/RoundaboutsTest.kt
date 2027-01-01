package pl.unomaps

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

private const val ROUTE = """{"routes":[{"legs":[{"steps":[
 {"maneuver":{"type":"depart","instruction":"Jedź."},
  "voiceInstructions":[{"announcement":"Skręć w lewo. Następnie: Wjedź na rondo i skorzystaj z czwartego zjazdu."}]},
 {"maneuver":{"type":"turn","instruction":"Skręć w lewo."},
  "voiceInstructions":[{"announcement":"Wjedź na rondo i skorzystaj z czwartego zjazdu."}],
  "bannerInstructions":[{"primary":{"text":"Skorzystaj z czwartego zjazdu.","components":[{"text":"Skorzystaj z czwartego zjazdu."}]}}]},
 {"maneuver":{"type":"roundabout","exit":4,"instruction":"Wjedź na rondo i skorzystaj z czwartego zjazdu."},
  "geometry":"_c`|@_c`|@_ibE_ibE"}
]}]}]}"""

private fun arm(roadClass: String, driveability: String) =
    """{"end_node":{"intersecting_edges":[{"road_class":"$roadClass","driveability":"$driveability"}]}}"""

/** Two car park entrances, a one-way road out, a road in, and the exit's own junction. */
private val ARMS = """{"edges":[
 ${arm("service_other", "both")},${arm("residential", "forward")},{"end_node":{}},${arm("residential", "backward")},
 ${arm("service_other", "both")},${arm("service_other", "both")}
]}"""

class RoundaboutsTest {
    private val words = ExitWords(strings("values-pl", "router_ordinals"), "%s zjazdu", "Następnie")

    private fun steps(answer: String) =
        JSONObject(answer).getJSONArray("routes").getJSONObject(0).getJSONArray("legs").getJSONObject(0).getJSONArray("steps")

    @Test
    fun countsNeitherCarParkEntranceNorTheExitsOwnJunction() {
        assertEquals(2, minorArms(ARMS))
    }

    @Test
    fun putsTheNumberRightEverywhereItIsSaid() = runBlocking {
        val steps = steps(countExits(ROUTE, words) { ARMS })
        assertEquals(2, steps.getJSONObject(2).getJSONObject("maneuver").getInt("exit"))
        val said = steps.toString()
        assertEquals(false, "czwartego" in said)
        assertEquals(5, Regex("drugiego").findAll(said).count())
    }

    @Test
    fun keepsTheRoutersNumberWhenItCannotBeAsked() = runBlocking {
        assertEquals(ROUTE, countExits(ROUTE, words) { throw IOException("no answer") })
    }
}
