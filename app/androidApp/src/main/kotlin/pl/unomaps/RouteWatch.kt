package pl.unomaps

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import java.util.IdentityHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.ferrostar.Route
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Section
import uniffi.unomaps_core.cellsAlong
import uniffi.unomaps_core.enforcementAllowed

/** How often reports along a route are asked for again: while it is looked at, and while it is driven. */
const val LOOK_AGAIN_MS = 60_000L
const val DRIVE_AGAIN_MS = 30_000L

/** A quicker way found during a drive, and the seconds it saves. */
data class Faster(val route: Route, val saves: Double)

private fun Route.line() = geometry.map { Point(it.lat, it.lng) }

private fun Route.paces() = steps.map { it.distance to it.duration }

/** What is reported along the routes on offer and the one being driven, however long they are. */
class RouteWatch(
    private val plugins: () -> Plugins, private val community: () -> Community,
    /** Whether cameras for the other direction are wanted too. */
    private val camerasBoth: () -> Boolean,
) {
    /** By route: the library's routes are large to compare and each answer brings new ones. */
    var offered by mutableStateOf<Map<Route, Obstacles>>(emptyMap(), neverEqualPolicy())
        private set

    /** On the route being driven. */
    var drive by mutableStateOf(Obstacles())
        private set

    /** Seconds the jams still ahead add to the drive. */
    var delayAhead by mutableStateOf(0.0)
        private set

    var faster by mutableStateOf<Faster?>(null)

    private var driveOf: Any? = null
    private var paces = emptyList<Pair<Double, Double>>()
    var driveLength = 0.0
        private set

    private suspend fun around(line: List<Point>): Pair<List<Heard>, List<Section>> {
        if (line.size < 2) return emptyList<Heard>() to emptyList()
        val cells = withContext(Dispatchers.Default) { cellsAlong(line.map { Geo(it.lat, it.lon) }) }
        val area = community().inCells(cells).with(plugins().inCells(cells))
        val heard = area.spots.filter {
            // Outside Poland police and camera reports are not shown.
            obstacleGroup(it.kind) !in setOf("police", "camera") || enforcementAllowed(it.at.lat, it.at.lon)
        }.map { Heard(it.id, it.kind, it.point, it.bearing, it.confirmed, area.ends[it.id]) }
        return heard to area.sections.filter { it.shape.firstOrNull()?.let { at -> enforcementAllowed(at.lat, at.lon) } == true }
    }

    /** Where drivers are slow along the route; null without a node to say. */
    private suspend fun slow(line: List<Point>): List<Slow>? {
        if (line.size < 2) return emptyList()
        val cells = withContext(Dispatchers.Default) { cellsAlong(line.map { Geo(it.lat, it.lon) }) }
        return try {
            community().traffic(cells).filter { it.level > 0 }.map { Slow(it.line, it.speed, it.level) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "no traffic for the route", failed)
            null
        }
    }

    /**
     * Seconds that jams add to a route being planned, `metres` long and taking `seconds`; null if nobody could be asked.
     */
    suspend fun jams(line: List<Point>, metres: Double, seconds: Double): Double? {
        val slow = slow(line) ?: return null
        val (heard, _) = around(line)
        return withContext(Dispatchers.Default) { obstacles(line, listOf(metres to seconds), heard, slow).delay() }
    }

    /** Where a route being planned runs into a closed road. */
    suspend fun closedOn(line: List<Point>): List<Point> {
        val (heard, _) = around(line)
        return withContext(Dispatchers.Default) { closures(line, heard).map { it.heard.at } }
    }

    suspend fun of(route: Route): Obstacles {
        val line = route.line()
        val (heard, sections) = around(line)
        val slow = slow(line).orEmpty()
        val both = camerasBoth()
        return withContext(Dispatchers.Default) {
            obstacles(line, route.paces(), heard, slow, both).copy(measured = measuredOn(line, sections))
        }
    }

    suspend fun look(routes: List<Route>) {
        val found = IdentityHashMap<Route, Obstacles>()
        routes.forEach { found[it] = of(it) }
        offered = found
    }

    fun seconds(route: Route) = route.steps.sumOf { it.duration } + (offered[route]?.delay() ?: 0.0)

    /**
     * The route being driven: `geometry` identifies it, and `steps` are the ones it had when new, in metres and
     * seconds. Returns what is still ahead with `left` metres to go.
     */
    suspend fun follow(
        geometry: Any, line: List<Point>, steps: List<Pair<Double, Double>>, left: Double,
    ): List<Obstacle> {
        if (geometry !== driveOf) {
            driveOf = geometry
            paces = steps
            drive = Obstacles()
            delayAhead = 0.0
            faster = null
            driveLength = line.zipWithNext(::distanceMetres).sum()
        }
        val (heard, sections) = around(line)
        val slow = slow(line).orEmpty()
        val both = camerasBoth()
        val pace = paces
        drive = withContext(Dispatchers.Default) {
            obstacles(line, pace, heard, slow, both).copy(measured = measuredOn(line, sections))
        }
        moved(left)
        return drive.found.filter { it.along > driveLength - left + 50 }
    }

    fun moved(left: Double) {
        delayAhead = drive.delay(driveLength - left)
    }

    fun clear() {
        driveOf = null
        drive = Obstacles()
        delayAhead = 0.0
        faster = null
    }
}
