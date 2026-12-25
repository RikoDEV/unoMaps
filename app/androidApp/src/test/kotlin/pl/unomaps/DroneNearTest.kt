package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class DroneNearTest {
    private val car = Point(52.0, 21.0)
    /** East from the car for about 14 km. */
    private val ahead = listOf(car, Point(52.0, 21.2))
    private fun heard(lat: Double, lon: Double, radius: Double = 0.0) = DroneAt("a", Point(lat, lon), radius, radius > 0)

    @Test
    fun tellsOfADroneByTheRoadAheadOnly() {
        val beside = heard(52.002, 21.1)
        val away = heard(52.02, 21.1)
        assertEquals(listOf(beside to false), dronesToTell(listOf(beside, away), car, ahead, emptyList()))
    }

    @Test
    fun aDeclaredAreaReachesAsFarAsItsRadius() {
        val wide = heard(52.008, 21.1, radius = 500.0)
        assertEquals(listOf(wide to false), dronesToTell(listOf(wide), car, ahead, emptyList()))
    }

    @Test
    fun tellsOfADroneByPoliceAroundEvenOffTheRoute() {
        val drone = heard(52.02, 21.0)
        assertEquals(listOf(drone to true), dronesToTell(listOf(drone), car, ahead, listOf(Point(52.021, 21.0))))
        // Police on the far side of the city say nothing about this drive.
        val far = heard(52.2, 21.0)
        assertEquals(emptyList<Pair<DroneAt, Boolean>>(), dronesToTell(listOf(far), car, ahead, listOf(far.at)))
    }

    @Test
    fun leavesTheOnesCloseByToTheUsualWarning() {
        assertEquals(emptyList<Pair<DroneAt, Boolean>>(), dronesToTell(listOf(heard(52.001, 21.001)), car, ahead, emptyList()))
    }
}
