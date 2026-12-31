package pl.unomaps

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** How long the car is carried on without news of it, before it is left to wait. */
private const val COAST_MS = 2_500L

/** How fast a correction is taken in: most of it within twice this. */
private const val EASE_MS = 700.0

/** After this long with nothing new the car does not move any more. */
const val SETTLED_MS = 4_000L

/** Further out than this the car is put there at once: a lost signal coming back, not speed. */
private const val LEAP_METRES = 80.0

/**
 * Where to draw the car at any moment. Positions come unevenly, a second apart or so, so it is not glided from one to
 * the next: it goes on from the last one at the speed measured there, along the line being driven where there is one,
 * and what that turns out to have been wrong by is taken away little by little. So it neither stops nor jumps.
 */
class Motion {
    private var base: Pose? = null
    private var speed = 0.0
    private var line: List<Point> = emptyList()
    private var fixedAt = 0L
    private var easedAt = 0L

    /** How far what was drawn stood from where the news put the car, when that came. */
    private var offLat = 0.0
    private var offLon = 0.0
    private var offTurn = 0.0

    /** A position: where, which way, how fast in metres a second, and the time of the clock [at] is asked by. */
    fun fix(pose: Pose, metresPerSecond: Double, along: List<Point>, now: Long) {
        val drawn = at(now)
        // The speed may be heard of apart from the position: that must not take the car back to where it was.
        if (base?.let { it.lat != pose.lat || it.lon != pose.lon } != false) fixedAt = now
        easedAt = now
        base = pose
        speed = metresPerSecond
        line = along
        val to = carried(coasted(now)) ?: pose
        if (drawn == null || distanceMetres(Point(drawn.lat, drawn.lon), Point(to.lat, to.lon)) > LEAP_METRES) {
            offLat = 0.0
            offLon = 0.0
            offTurn = 0.0
        } else {
            offLat = drawn.lat - to.lat
            offLon = drawn.lon - to.lon
            // The short way round.
            offTurn = ((drawn.bearing - to.bearing) % 360 + 540) % 360 - 180
        }
    }

    fun at(now: Long): Pose? {
        val on = carried(coasted(now)) ?: return null
        val left = exp(-(now - easedAt).coerceAtLeast(0) / EASE_MS)
        return Pose(on.lat + offLat * left, on.lon + offLon * left, (on.bearing + offTurn * left + 360) % 360)
    }

    /** Seconds the car has been going on since its newest position. */
    private fun coasted(now: Long) = (now - fixedAt).coerceIn(0, COAST_MS) / 1000.0

    fun clear() {
        base = null
    }

    /** Where the car has got to `seconds` after its newest position. */
    private fun carried(seconds: Double): Pose? {
        val from = base ?: return null
        val point = Point(from.lat, from.lon)
        // Barely moving, a position wanders more than the car goes.
        val moving = speed > 1.0
        val on = if (moving) ahead(line, point, speed * seconds) else null
        if (on != null) return Pose(on.first.lat, on.first.lon, on.second)
        if (!moving) return from
        val metres = speed * seconds
        val way = Math.toRadians(from.bearing)
        return Pose(
            from.lat + metres * cos(way) / 111_320.0,
            from.lon + metres * sin(way) / (111_320.0 * cos(Math.toRadians(from.lat))),
            from.bearing,
        )
    }
}
