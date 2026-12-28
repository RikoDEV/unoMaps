package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.unomaps_core.Category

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
    fun theSecondBeepIsOnUntilSwitchedOff() {
        assertEquals(true, WarningSettings.fromJson("{}").closeBeep)
        assertEquals(false, WarningSettings.fromJson(WarningSettings(closeBeep = false).toJson()).closeBeep)
    }
}
