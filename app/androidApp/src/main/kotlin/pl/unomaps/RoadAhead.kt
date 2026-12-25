package pl.unomaps

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Metres driven before the road ahead is searched again, and after a search that found nothing. */
private const val SEARCH_EVERY = 40_000.0
private const val SEARCH_EMPTY = 20_000.0
/** Never more often than this, whatever the route does. */
private const val SEARCH_PAUSE = 120_000L

/** What the road ahead is watched for. */
enum class AheadKind { Fuel, Rest, Toll }

data class Sight(val kind: AheadKind, val place: Place)

/** Something on the route still to come, and the metres to it by the route. */
data class Upcoming(val kind: AheadKind, val place: Place, val far: Double)

/**
 * Those of `seen` that lie on `route`: stations and rest areas a driver can pull into, and the toll gates the route goes
 * through. A toll plaza is mapped as one gate to a lane, so gates close together count once.
 */
fun onRoute(route: List<Point>, seen: List<Sight>, divided: (Point) -> Boolean): List<Station<Sight>> {
    val (gates, sides) = seen.partition { it.kind == AheadKind.Toll }
    val through = stations(route, gates, { false }, within = 25.0) { it.place.point }
    val plazas = through.filterIndexed { i, gate -> i == 0 || through[i - 1].fromEnd - gate.fromEnd > 500 }
    return (stations(route, sides, divided) { it.place.point } + plazas).sortedByDescending { it.fromEnd }
}

/** The next of each kind, nearest first, with `left` metres of the route still to drive. */
fun upcoming(placed: List<Station<Sight>>, left: Double): List<Upcoming> = placed
    .filter { left - it.fromEnd > 30 }
    .distinctBy { it.place.kind }
    .map { Upcoming(it.place.kind, it.place.place, left - it.fromEnd) }

/**
 * Filling stations, rest areas and toll gates on the route being driven. The road ahead is searched once and the
 * distances then counted down here: the server is asked again only when the car has used up what was found.
 */
class RoadAhead(
    private val scope: CoroutineScope, private val truck: () -> Boolean, private val unnamed: (AheadKind) -> String,
) {
    /** The next of each kind, nearest first; empty when none is known. */
    var next by mutableStateOf<List<Upcoming>>(emptyList())
        private set

    private var found = emptyList<Sight>()
    private var placed = emptyList<Station<Sight>>()
    private var route: List<Point> = emptyList()
    private var routeOf: Any? = null
    private var roadsOf: List<Stretch> = emptyList()
    private var searchedForTruck = false
    private var searchedAt: Long? = null
    private var driven = 0.0
    private var last: Point? = null
    private var job: Job? = null
    private var placing: Job? = null

    /** `geometry` identifies the route: a new list is a new route. `left` is the metres of it still to drive. */
    fun update(geometry: List<Any>, points: () -> List<Point>, car: Point, left: Double, now: Long, roads: List<Stretch>) {
        last?.let { driven += distanceMetres(it, car) }
        last = car
        if (geometry !== routeOf) {
            routeOf = geometry
            route = points()
            roadsOf = roads
            next = emptyList()
            place()
        } else if (roads !== roadsOf) {
            // Road details arrive after the route; they say where the far side is out of reach.
            roadsOf = roads
            place()
        }
        next = upcoming(placed, left)
        val since = searchedAt
        val due = since == null || searchedForTruck != truck() ||
            now - since >= SEARCH_PAUSE && job?.isActive != true && placing?.isActive != true &&
            (driven >= (if (found.isEmpty()) SEARCH_EMPTY else SEARCH_EVERY) || next.isEmpty() && found.isNotEmpty())
        if (due) search(car, now)
    }

    fun clear() {
        job?.cancel()
        placing?.cancel()
        next = emptyList()
        found = emptyList()
        placed = emptyList()
        route = emptyList()
        routeOf = null
        roadsOf = emptyList()
        searchedAt = null
        driven = 0.0
        last = null
    }

    private fun search(car: Point, now: Long) {
        val forTruck = truck()
        searchedForTruck = forTruck
        searchedAt = now
        driven = 0.0
        val line = aheadLine(route, car)
        if (line.size < 2) return
        job?.cancel()
        job = scope.launch {
            found = try {
                PlaceApi.roadAhead(line, forTruck, unnamed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "nothing known about this stretch", failed)
                emptyList()
            }
            place()
        }
    }

    /** Where the route passes what was found; a changed route may no longer pass some of it. */
    private fun place() {
        placing?.cancel()
        placed = emptyList()
        val line = route
        val seen = found
        val roads = roadsOf
        placing = scope.launch {
            placed = withContext(Dispatchers.Default) {
                onRoute(line, seen) { spot -> roadAt(roads, spot)?.fast == true }
            }
        }
    }
}
