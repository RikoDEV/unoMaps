package pl.unomaps

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidanceTest {
    @Test
    fun readsSpeedLimits() {
        assertEquals(50, speedLimitKmh("""{"maxspeed":{"unit":"km/h","speed":50}}"""))
        assertEquals(48, speedLimitKmh("""{"maxspeed":{"unit":"mph","speed":30}}"""))
        assertNull(speedLimitKmh("""{"maxspeed":{"unknown":true}}"""))
        assertNull(speedLimitKmh("""{"maxspeed":{"none":true}}"""))
        assertNull(speedLimitKmh("{}"))
        assertNull(speedLimitKmh(null))
    }

    @Test
    fun asksForWhatTheDriverWantsToAvoid() {
        val plain = JSONObject(routeOptions("pl", avoidTolls = false, avoidMotorways = false))
        assertEquals("pl-PL", plain.getString("language"))
        assertEquals(0, plain.getJSONObject("costing_options").getJSONObject("auto").length())
        val avoiding = JSONObject(routeOptions("de", avoidTolls = true, avoidMotorways = true))
        assertEquals("en-US", avoiding.getString("language"))
        val auto = avoiding.getJSONObject("costing_options").getJSONObject("auto")
        assertEquals(0, auto.getInt("use_tolls"))
        assertEquals(0, auto.getInt("use_highways"))
    }

    @Test
    fun forgetsOldDrives() {
        val hour = 3_600_000L
        assertTrue(resumable(savedAt = 10 * hour, now = 11 * hour))
        assertFalse(resumable(savedAt = 10 * hour, now = 17 * hour))
        assertFalse(resumable(savedAt = 0, now = 1_700_000_000_000))
    }

    @Test
    fun formatsDurations() {
        assertEquals("1 min", formatDuration(10.0))
        assertEquals("45 min", formatDuration(2700.0))
        assertEquals("1 h 05 min", formatDuration(3900.0))
    }
}
