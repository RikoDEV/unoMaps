package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripExportTest {
    private val road = List(10) { Point(52.0 + it * 0.0003, 21.0) }

    private fun trip(path: List<Point>, from: String?) = Trip(
        JSONObject("""{"start_ms":0,"end_ms":60000,"metres":900,"top_kmh":50,"known_metres":0,"brakes":1,
            "accelerations":0,"corners":0,"to":null,"speeding_points":0,"braking_points":0,"acceleration_points":0,
            "cornering_points":0,"score":90}""")
            .put("from", from ?: JSONObject.NULL)
            .put("path", JSONArray(path.map { JSONArray(listOf(it.lat, it.lon)) })),
    )

    @Test fun aJumpIsNotDrawnAsARoad() {
        val elsewhere = List(3) { Point(50.0 + it * 0.0003, 20.9) }
        assertEquals(listOf(road, elsewhere), pieces(road + elsewhere))
        // The other end of the country is left out of the picture.
        assertEquals(listOf(road), drawn(road + elsewhere))
        // A long drive keeps points far apart, and is one piece all the same.
        val long = List(10) { Point(50.0 + it * 0.02, 21.0) }
        assertEquals(listOf(long), pieces(long))
    }

    @Test fun gpxEscapesNamesAndCutsAtJumps() {
        val text = gpx(listOf(trip(road + Point(50.0, 21.0), "A<&>B")))
        assertTrue(text, "A&lt;&amp;&gt;B" in text)
        assertEquals(2, text.split("<trkseg>").size - 1)
    }

    @Test fun csvKeepsNamesFromBeingFormulas() {
        val lines = csv(listOf(trip(road, "=1+\"2\""))).trim().lines()
        assertEquals(2, lines.size)
        assertEquals("1970-01-01T00:00:00Z,1970-01-01T00:01:00Z,\"'=1+\"\"2\"\"\",\"\",900,60,50,90,1,0,0", lines[1])
    }
}
