package pl.unomaps

/** How close to the route, or to a police report, a drone has to be, beyond the radius a flight declared. */
private const val DRONE_NEAR = 500.0
/** Police reports farther off than this are somebody else's business. */
private const val POLICE_AROUND = 5_000.0

/** A drone, or the area of a declared flight: `radius` is 0 for one heard by radio. */
data class DroneAt(val id: String, val at: Point, val radius: Double, val declared: Boolean)

/**
 * The drones worth a word beyond those close to the car, which the warnings already tell of: one near the road still
 * ahead, or one near a police report. `true` marks the police case, which is said in preference.
 */
fun dronesToTell(drones: List<DroneAt>, car: Point, ahead: List<Point>, police: List<Point>): List<Pair<DroneAt, Boolean>> {
    val around = police.filter { distanceMetres(car, it) <= POLICE_AROUND }
    return drones.filter { distanceMetres(car, it.at) > DRONE_NEAR + it.radius }.mapNotNull { drone ->
        val reach = DRONE_NEAR + drone.radius
        when {
            around.any { distanceMetres(it, drone.at) <= reach } -> drone to true
            ahead.size > 1 && onLine(ahead, drone.at).off <= reach -> drone to false
            else -> null
        }
    }
}
