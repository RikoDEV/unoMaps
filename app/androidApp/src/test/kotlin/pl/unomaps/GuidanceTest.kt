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
        val plain = JSONObject(routeOptions("pl-PL", avoidTolls = false, avoidMotorways = false))
        assertEquals("pl-PL", plain.getString("language"))
        assertEquals(0, plain.getJSONObject("costing_options").getJSONObject("auto").length())
        val avoiding = JSONObject(routeOptions("en-US", avoidTolls = true, avoidMotorways = true))
        assertEquals("en-US", avoiding.getString("language"))
        val auto = avoiding.getJSONObject("costing_options").getJSONObject("auto")
        assertEquals(0, auto.getInt("use_tolls"))
        assertEquals(0, auto.getInt("use_highways"))
    }

    @Test
    fun keepsOffFerriesAndUnpavedRoadsUntilThereIsNoOtherWay() {
        val truck = JSONObject().put("height", 4.0)
        val asked = routeOptions("pl-PL", false, false, avoidFerries = true, avoidUnpaved = true, truck = truck)
        val costs = JSONObject(asked).getJSONObject("costing_options").getJSONObject("truck")
        assertEquals(0, costs.getInt("use_ferry"))
        assertTrue(costs.getBoolean("exclude_unpaved"))
        val eased = JSONObject(withUnpaved(asked)!!).getJSONObject("costing_options").getJSONObject("truck")
        assertFalse(eased.has("exclude_unpaved"))
        assertEquals(0, eased.getInt("use_ferry"))
        assertEquals(4.0, eased.getDouble("height"), 0.0)
        assertNull(withUnpaved(routeOptions("pl-PL", true, true, avoidFerries = true)))
    }

    @Test
    fun asksForOtherRoutesAtATimeThatStandsStill() {
        val sent = JSONObject(leavingAt(routeOptions("pl-PL", false, false), java.time.LocalDateTime.of(2026, 1, 2, 3, 4, 59)))
        assertEquals(2, sent.getInt("alternates"))
        assertEquals(3, sent.getJSONObject("date_time").getInt("type"))
        assertEquals("2026-01-02T03:04", sent.getJSONObject("date_time").getString("value"))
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
