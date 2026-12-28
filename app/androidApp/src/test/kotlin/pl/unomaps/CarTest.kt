package pl.unomaps

import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.unomaps_core.Kind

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

    @Test
    fun wordsToSearchForWithPluses() {
        assertEquals(null to "coffee shop", geoRequest("geo:0,0?q=coffee+shop&mode=w&intent=navigation"))
    }

    @Test
    fun thingsAskedAloud() {
        assertEquals(mapOf("act" to "mute"), spokenAct("geo.action:?act=mute"))
        assertEquals(
            mapOf("act" to "report_crash", "accident_type" to "major"),
            spokenAct("geo.action:?act=report_crash&accident_type=major"),
        )
        assertNull(spokenAct("geo.action:"))
        assertNull(spokenAct("geo:0,0?q=act=mute"))
    }

    @Test
    fun reportsMadeAloud() {
        fun of(vararg act: Pair<String, String>) = spokenReport(mapOf(*act))
        assertEquals(
            SpokenReport(ReportGroup.Police, Kind.POLICE, otherSide = true),
            of("act" to "report_police", "road_direction" to "other_side"),
        )
        assertEquals(Kind.CRASH_MAJOR, of("act" to "report_crash", "accident_type" to "major")?.kind)
        assertEquals(Kind.POTHOLE, of("act" to "report_hazard", "hazard_type" to "pothole")?.kind)
        // Not said how much is closed: the driver is asked, not guessed for.
        assertEquals(SpokenReport(ReportGroup.Closure, null, otherSide = false), of("act" to "report_road_closure"))
        // There is no kind for it, so nothing else is sent in its place.
        assertNull(of("act" to "report_hazard", "hazard_type" to "broken_traffic_light"))
        assertNull(of("act" to "mute"))
    }
}
