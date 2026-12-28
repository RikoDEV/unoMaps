package pl.unomaps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val town = Road("secondary", 10, "road")
private val country = Road("primary", 1, "road")
private val motorway = Road("motorway", 2, "road")

class SpeedTest {
    private fun SpeedWarner.at(second: Int, speed: Int, limit: Int? = 50, settings: SpeedSettings = SpeedSettings()) =
        update(speed, limit, town, settings, second * 1000L)

    @Test
    fun guessesOnlyWhereItIsSafe() {
        assertEquals(Limit(50, true), limitFor(null, town, Vehicle.Car))
        assertEquals(Limit(140, true), limitFor(null, motorway, Vehicle.Car))
        assertEquals(Limit(20, true), limitFor(null, Road("residential", 9, "living_street"), Vehicle.Car))
        assertNull(limitFor(null, country, Vehicle.Car))
        assertNull(limitFor(null, Road("trunk", 9, "road"), Vehicle.Car))
        assertNull(limitFor(null, null, Vehicle.Car))
        assertEquals(Limit(70, false), limitFor(70, town, Vehicle.Car))
    }

    @Test
    fun knowsTheLimitOfSideStreets() {
        fun of(roadClass: String, density: Int, street: Boolean, use: String = "road") =
            defaultLimit(Road(roadClass, density, use, street = street))
        assertEquals(50, of("residential", 0, street = false))
        assertEquals(50, of("service_other", 1, street = false, use = "service_road"))
        assertNull(of("service_other", 1, street = false, use = "parking_aisle"))
        assertEquals(50, of("tertiary", 4, street = true))
        assertEquals(50, of("unclassified", 6, street = false))
        // As likely open road as a village.
        assertNull(of("unclassified", 1, street = false))
        assertNull(of("tertiary", 3, street = true))
        assertNull(of("primary", 5, street = true))
        assertNull(of("primary", 7, street = false))
    }

    @Test
    fun showsALikelyLimitWithoutWarningByIt() {
        val village = Road("tertiary", 2, "road", street = true)
        assertEquals(Limit(50, estimated = true, doubtful = true), limitFor(null, village, Vehicle.Car))
        assertNull(limitFor(null, village, Vehicle.Car)!!.sure)
        assertEquals(Limit(90, false), limitFor(90, village, Vehicle.Car))
        assertEquals(50, limitFor(null, village.copy(density = 4), Vehicle.Car)!!.sure)
        assertNull(limitFor(null, village.copy(street = false), Vehicle.Car))
        assertNull(limitFor(null, Road("primary", 1, "road", street = true), Vehicle.Car))
        assertNull(limitFor(null, Road("trunk", 3, "road", street = true), Vehicle.Car))
    }

    @Test
    fun holdsHeavyVehiclesBelowTheSign() {
        assertEquals(Limit(80, false), limitFor(140, motorway, Vehicle.Truck))
        assertEquals(Limit(70, false), limitFor(90, country, Vehicle.Trailer))
        assertEquals(Limit(50, false), limitFor(50, town, Vehicle.Truck))
        assertEquals(Limit(90, false), limitFor(90, country, Vehicle.Motorcycle))
    }

    @Test
    fun waitsThreeSecondsAndWarnsOnce() {
        val warner = SpeedWarner()
        assertEquals(SpeedStatus(SpeedColour.Amber, SpeedAlert.None), warner.at(0, 58))
        assertEquals(SpeedStatus(SpeedColour.Red, SpeedAlert.None), warner.at(1, 65))
        assertEquals(SpeedAlert.None, warner.at(3, 65).alert)
        assertEquals(SpeedAlert.Warn, warner.at(4, 65).alert)
        assertEquals(SpeedAlert.None, warner.at(60, 65).alert)
        assertEquals(SpeedColour.Normal, warner.at(61, 50).colour)
        warner.at(62, 65)
        assertEquals(SpeedAlert.Warn, warner.at(65, 65).alert)
    }

    @Test
    fun aBlipOfNoiseIsNotHeard() {
        val warner = SpeedWarner()
        warner.at(0, 65)
        warner.at(2, 55)
        assertEquals(SpeedAlert.None, warner.at(3, 65).alert)
    }

    @Test
    fun repeatsSeverelyAndOnlyWhenAsked() {
        val warner = SpeedWarner()
        val repeat = SpeedSettings(repeatSeconds = 15)
        warner.at(0, 65, settings = repeat)
        assertEquals(SpeedAlert.Warn, warner.at(3, 65, settings = repeat).alert)
        assertEquals(SpeedAlert.None, warner.at(10, 65, settings = repeat).alert)
        assertEquals(SpeedAlert.Warn, warner.at(18, 65, settings = repeat).alert)
        warner.at(19, 101)
        assertEquals(SpeedAlert.Severe, warner.at(22, 101).alert)
        assertEquals(SpeedAlert.None, warner.at(40, 101).alert)
    }

    @Test
    fun staysQuietWhenOffOrUnknown() {
        val warner = SpeedWarner()
        val off = SpeedSettings(enabled = false)
        assertEquals(SpeedStatus(SpeedColour.Normal, SpeedAlert.None), warner.at(0, 99, settings = off))
        assertEquals(SpeedStatus(SpeedColour.Normal, SpeedAlert.None), warner.at(9, 99, limit = null))
    }

    @Test
    fun tolerancesByPercentAndRoad() {
        assertEquals(14, SpeedSettings(tolerance = 10, percent = true).toleranceFor(140, motorway))
        val split = SpeedSettings(tolerance = 5, separate = true, toleranceOutside = 15, toleranceFast = 20)
        assertEquals(5, split.toleranceFor(50, town))
        assertEquals(15, split.toleranceFor(90, country))
        assertEquals(20, split.toleranceFor(120, motorway))
    }

    @Test
    fun settingsSurviveStorage() {
        val chosen = SpeedSettings(tolerance = 3, style = WarningStyle.Voice, repeatSeconds = 30, vehicle = Vehicle.Truck)
        assertEquals(chosen, SpeedSettings.fromJson(chosen.toJson()))
        assertEquals(SpeedSettings(), SpeedSettings.fromJson(null))
    }

    @Test
    fun lorriesMayNotOvertakeOnTwoLaneMotorwaysAndExpressways() {
        val motorway = Road("motorway", 0, "road", 2)
        assertTrue(noOvertaking(40.0, motorway, null))
        assertFalse(noOvertaking(3.5, motorway, null))
        assertFalse(noOvertaking(40.0, motorway.copy(lanes = 3), null))
        assertFalse(noOvertaking(40.0, motorway.copy(use = "ramp"), null))
        assertTrue(noOvertaking(18.0, Road("trunk", 0, "road", 2), 120))
        // A national road through a town, two lanes each way.
        assertFalse(noOvertaking(18.0, Road("trunk", 9, "road", 2), 70))
    }
}
