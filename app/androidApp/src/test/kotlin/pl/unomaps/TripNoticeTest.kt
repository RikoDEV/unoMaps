package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class TripNoticeTest {
    @Test
    fun aDriveIsCountedFromWhereItBegan() {
        val trip = TripProgress()
        val route = Any()
        assertEquals(0.0 to 1_000.0, trip.update(route, 1_000.0) { 1_000.0 })
        assertEquals(400.0 to 1_000.0, trip.update(route, 600.0) { error("measured once a route") })
    }

    @Test
    fun anotherRouteDoesNotSendTheBarBack() {
        val trip = TripProgress()
        trip.update(Any(), 1_000.0) { 1_000.0 }
        val first = Any()
        trip.update(first, 1_000.0) { 1_000.0 }
        trip.reset()
        trip.update(first, 1_000.0) { 1_000.0 }
        trip.update(first, 700.0) { 1_000.0 }
        // Off the road after 300 m, and 900 m still to go another way.
        assertEquals(300.0 to 1_200.0, trip.update(Any(), 900.0) { 900.0 })
        assertEquals(300.0, trip.before, 0.0)
    }

    @Test
    fun stopsCutTheDriveIntoPiecesThatAddUp() {
        assertEquals(listOf(1_000), legs(1_000, emptyList()))
        assertEquals(listOf(200, 500, 300), legs(1_000, listOf(700, 200)))
        // A stop at either end, twice over or past it cuts nothing.
        assertEquals(listOf(200, 800), legs(1_000, listOf(0, 200, 200, 1_000, 1_500)))
    }
}
