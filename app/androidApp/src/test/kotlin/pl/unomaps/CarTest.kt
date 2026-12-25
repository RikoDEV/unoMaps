package pl.unomaps

import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType

class CarTest {
    @Test
    fun manoeuvresAsTheCarNamesThem() {
        fun of(type: ManeuverType, modifier: ManeuverModifier? = null, exit: Int? = null) =
            maneuverType(type, modifier, exit)
        assertEquals(Maneuver.TYPE_TURN_NORMAL_LEFT, of(ManeuverType.TURN, ManeuverModifier.LEFT))
        assertEquals(Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT, of(ManeuverType.OFF_RAMP, ManeuverModifier.SLIGHT_RIGHT))
        assertEquals(Maneuver.TYPE_FORK_LEFT, of(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT))
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, of(ManeuverType.ROUNDABOUT, exit = 2))
        assertEquals(Maneuver.TYPE_ROUNDABOUT_ENTER_CCW, of(ManeuverType.ROUNDABOUT))
        assertEquals(Maneuver.TYPE_DESTINATION, of(ManeuverType.ARRIVE, ManeuverModifier.LEFT))
        assertEquals(Maneuver.TYPE_STRAIGHT, of(ManeuverType.NEW_NAME))
    }

    @Test
    fun laneArrows() {
        assertEquals(LaneDirection.SHAPE_SLIGHT_RIGHT, laneShape("slight right"))
        assertEquals(LaneDirection.SHAPE_SHARP_LEFT, laneShape("sharp_left"))
        assertEquals(LaneDirection.SHAPE_UNKNOWN, laneShape("sideways"))
    }

    @Test
    fun addressesToGoTo() {
        assertEquals(Point(52.2, 21.0) to null, geoRequest("geo:52.2,21.0"))
        assertEquals(Point(52.2, 21.0) to null, geoRequest("geo:0,0?q=52.2,21.0(Home)"))
        assertEquals(null to "Marszałkowska 1", geoRequest("geo:0,0?q=Marszałkowska 1"))
        assertEquals(Point(52.2, 21.0) to "Dworzec", geoRequest("geo:52.2,21.0?q=Dworzec&z=14"))
        assertNull(geoRequest("geo:0,0").first)
    }
}
