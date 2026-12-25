package pl.unomaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * Every parser of what comes from a server or the air, fed rubbish. A server's answer may be
 * refused, which callers expect as a JSONException or a failed check; anything else would end the app. The seed is
 * fixed, so that a failure can be had again.
 */
class FuzzTest {
    private val rounds = 3_000

    private val odd: List<Any> = listOf(
        JSONObject.NULL, "", "x", "-1", "NaN", "52.2", 0, -1, 1, Int.MAX_VALUE, Long.MIN_VALUE, 1e308, -1e308, 0.5,
        true, false,
    )

    /** `value` with some of what is in it swapped for something else, left out or cut short. */
    private fun spoil(value: Any?, random: Random): Any = when {
        random.nextInt(14) == 0 -> when (random.nextInt(4)) {
            0 -> JSONObject()
            1 -> JSONArray()
            else -> odd.random(random)
        }
        value is JSONObject -> JSONObject().also { copy ->
            value.keys().asSequence().toList().forEach { if (random.nextInt(12) != 0) copy.put(it, spoil(value.get(it), random)) }
        }
        value is JSONArray -> JSONArray().also { copy ->
            (0 until value.length()).forEach { if (random.nextInt(12) != 0) copy.put(spoil(value.get(it), random)) }
        }
        else -> value ?: JSONObject.NULL
    }

    private fun fuzz(sample: String, parse: (String) -> Unit) {
        // The sample itself has to get through, or the rounds prove little.
        parse(sample)
        val random = Random(7)
        val shape: Any = if (sample.trimStart().startsWith("[")) JSONArray(sample) else JSONObject(sample)
        repeat(rounds) {
            var input = spoil(shape, random).toString()
            if (random.nextInt(10) == 0) input = input.take(random.nextInt(input.length + 1))
            try {
                parse(input)
            } catch (expected: JSONException) {
                // Refused.
            } catch (expected: IllegalStateException) {
                // Refused by a check.
            } catch (unexpected: Throwable) {
                fail("$unexpected for $input")
            }
        }
    }

    private val tags = """{"name":"Orlen","amenity":"fuel","addr:city":"Warszawa","opening_hours":"24/7","phone":"1"}"""
    private val overpass = """{"elements":[{"type":"node","id":1,"lat":52.2,"lon":21.0,"tags":$tags},
        {"center":{"lat":52.1,"lon":21.1},"tags":{"highway":"rest_area"}},{"lat":52.0,"lon":21.0,"tags":{"barrier":"toll_booth"}}]}"""

    @Test
    fun placeSearchAnswers() {
        val photon = """{"features":[{"geometry":{"coordinates":[21.0,52.2]},"properties":{"name":"A","street":"B",
            "housenumber":"1","city":"C","osm_key":"amenity","osm_value":"fuel"}}]}"""
        fuzz(photon) { parsePhoton(it) }
        fuzz(photon) { parseTown(it) }
        fuzz(overpass) { parseOverpass(it, "?", Point(52.0, 21.0)) }
        fuzz(overpass) { parseAhead(it) { kind -> kind.name } }
    }

    @Test
    fun nodeAnswers() {
        val area = """{"drivers":3,"markers":[{"id":"a","kind":"police","lat":52.2,"lon":21.0,"bearing":90.0,"road":"r",
            "reports":1,"yes":1,"no":0,"confirmed":true,"end":[52.3,21.1],"time":1,"expires":2}],
            "cameras":[{"id":"c","lat":52.2,"lon":21.0,"bearing":1.0,"limit":50}],
            "sections":[{"id":"s","shape":[[52.2,21.0],[52.3,21.1]],"start":[52.2,21.0],"end":[52.3,21.1],"length":100.0,"limit":70}]}"""
        fuzz(area) { parseArea(it) }
        fuzz("""[{"level":2,"line":[[52.2,21.0],[52.3,21.1]]}]""") { parseTraffic(it) }
    }

    @Test
    fun routerAnswers() {
        val match = """{"matched_points":[{"lat":52.2,"lon":21.0,"type":"matched","edge_index":0}],
            "edges":[{"speed_limit":50,"names":["A"],"road_class":"primary","use":"road","density":5,"lane_count":2,
            "way_id":1,"begin_shape_index":0,"end_shape_index":1,"traffic_signal":true}],"shape":"_p~iF~ps|U_ulLnnqC"}"""
        fuzz(match) { parseMatch(it) }
        fuzz(match) { parseRoads(it) }
        val route = """{"routes":[{"geometry":"_p~iF~ps|U_ulLnnqC","legs":[{"steps":[{"distance":10.0,"name":"A",
            "ref":"7","destinations":"B","exits":"2","maneuver":{"type":"turn","modifier":"left","location":[21.0,52.2]},
            "intersections":[{"lanes":[{"valid":true,"indications":["left"],"valid_indication":"left"}]}]}]}]}]}"""
        fuzz(route) { parseTurns(it) }
    }

    @Test
    fun whatIsKeptOnThePhone() {
        fuzz("""[{"name":"A","detail":"B","lat":52.2,"lon":21.0}]""") { placesFromJson(it) }
        fuzz(SpeedSettings().toJson()) { SpeedSettings.fromJson(it) }
        fuzz(WarningSettings().toJson()) { WarningSettings.fromJson(it) }
    }

    @Test
    fun droneBroadcasts() {
        val random = Random(7)
        repeat(100_000) {
            val bytes = random.nextBytes(random.nextInt(0, 260))
            // Often enough a message that looks right at the start, to get past the first checks.
            if (bytes.size > 5 && random.nextBoolean()) {
                bytes[0] = 0x0D
                bytes[2] = if (random.nextBoolean()) 0x10 else 0xF0.toByte()
                bytes[3] = 25
                bytes[4] = random.nextInt(0, 12).toByte()
            }
            RemoteId.fromAdvert(bytes)
            RemoteId.decode(bytes)
        }
    }
}
