package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Spot

class WarningsTest {
    @Test
    fun weightLimitsAreNotReadOutUnlessAskedFor() {
        assertEquals(Sound.Chime, WarningSettings().sound(Category.TRUCK, "weight_limit"))
        assertEquals(Sound.Voice, WarningSettings().sound(Category.TRUCK, "low_bridge"))
        assertEquals(Sound.Voice, WarningSettings(sayWeight = true).sound(Category.TRUCK, "weight_limit"))
        val silenced = WarningSettings(sounds = mapOf(Category.TRUCK to Sound.Silent))
        assertEquals(Sound.Silent, silenced.sound(Category.TRUCK, "weight_limit"))
    }

    @Test
    fun camerasForTheOtherDirectionAreOffUntilAskedFor() {
        assertEquals(false, WarningSettings.fromJson("{}").camerasBoth)
        assertEquals(true, WarningSettings.fromJson(WarningSettings(camerasBoth = true).toJson()).camerasBoth)
    }

    @Test
    fun theLimitIsSaidWithASpeedCamera() {
        fun of(kind: String, limit: UInt?, otherSide: Boolean = false, heavy: Boolean = false, fast: Boolean = false) =
            limitToSay(
                Spot(
                    id = "n1", kind = kind, at = Geo(52.0, 21.0), bearing = null, road = null, confirmed = true,
                    limit = limit, size = null, brand = null,
                ),
                otherSide, heavy, fast,
            )
        assertEquals(50, of("camera", 50u))
        assertEquals(90, of("speed_camera", 90u))
        assertNull(of("camera", null))
        assertNull(of("camera", 50u, otherSide = true))
        assertNull(of("red_light", 50u))
        assertEquals(70, of("camera", 90u, heavy = true))
        assertEquals(80, of("camera", 100u, heavy = true, fast = true))
    }

    @Test
    fun theSecondBeepIsOnUntilSwitchedOff() {
        assertEquals(true, WarningSettings.fromJson("{}").closeBeep)
        assertEquals(false, WarningSettings.fromJson(WarningSettings(closeBeep = false).toJson()).closeBeep)
    }
}
