package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType

class JunctionTest {
    @Test
    fun eachKindOfJunctionHasItsPicture() {
        assertEquals(Junction.Roundabout(270f), junction(ManeuverType.ROUNDABOUT, ManeuverModifier.LEFT, 270))
        assertEquals(Junction.Roundabout(90f), junction(ManeuverType.EXIT_ROTARY, ManeuverModifier.RIGHT, null))
        assertEquals(Junction.Fork(-45f), junction(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT, null))
        assertEquals(Junction.OffRamp(right = true), junction(ManeuverType.OFF_RAMP, ManeuverModifier.SLIGHT_RIGHT, null))
        assertEquals(Junction.UTurn, junction(ManeuverType.TURN, ManeuverModifier.U_TURN, null))
        assertEquals(Junction.Arrive, junction(ManeuverType.ARRIVE, ManeuverModifier.LEFT, null))
        assertEquals(Junction.Turn(0f), junction(ManeuverType.NEW_NAME, ManeuverModifier.STRAIGHT, null))
    }

    @Test
    fun theArrowOnTheMapCoversALittleOfEachSide() {
        val corner = Point(50.0, 20.0)
        val line = turnLine(listOf(Point(49.99, 20.0), corner), emptyList(), listOf(corner, Point(50.0, 20.01)))
        assertEquals(3, line.size)
        assertEquals(35.0, distanceMetres(line[0], line[1]), 0.5)
        assertEquals(30.0, distanceMetres(line[1], line[2]), 0.5)
    }
}
