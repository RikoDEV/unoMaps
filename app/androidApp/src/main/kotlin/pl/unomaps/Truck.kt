package pl.unomaps

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.TruckCheck
import uniffi.unomaps_core.TruckIndex
import uniffi.unomaps_core.TruckSize
import uniffi.unomaps_core.cellsAlong
import uniffi.unomaps_core.truckBan
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil

/** Ways to start a new vehicle; the figures are only a starting point, to be replaced with the real ones. */
enum class TruckPreset(val label: Int, val truck: Truck) {
    Semi(R.string.truck_semi, Truck(4.0, 2.55, 16.5, 40.0, 11.5, 5, false, 80)),
    Rigid(R.string.truck_rigid, Truck(3.8, 2.55, 9.0, 18.0, 11.5, 2, false, 80)),
    Van(R.string.truck_van, Truck(2.8, 2.2, 6.0, 3.5, 2.2, 2, false, 90)),
}

/** One lorry, bus or camper: metres, tonnes and km/h. `confirmed` once the driver says these are its real figures. */
data class Truck(
    val height: Double, val width: Double, val length: Double, val weight: Double, val axleLoad: Double,
    val axles: Int, val hazmat: Boolean, val topSpeed: Int, val confirmed: Boolean = false,
) {
    val size get() = TruckSize(height, width, length, weight, axleLoad, hazmat)

    fun toJson(): JSONObject = JSONObject().put("height", height).put("width", width).put("length", length)
        .put("weight", weight).put("axleLoad", axleLoad).put("axles", axles).put("hazmat", hazmat)
        .put("topSpeed", topSpeed).put("confirmed", confirmed)

    /**
     * What the router is told. Sizes are rounded up: safe, and they say less about which vehicle this is. Nothing
     * that makes the router ignore a restriction is ever set.
     */
    fun costing(): JSONObject {
        fun up(v: Double) = ceil(v * 10 - 1e-9) / 10
        return JSONObject().put("height", up(height)).put("width", up(width)).put("length", up(length))
            .put("weight", up(weight)).put("axle_load", up(axleLoad)).put("axle_count", axles)
            .put("hazmat", hazmat).put("top_speed", topSpeed).put("use_truck_route", 0.6)
    }

    companion object {
        fun of(o: JSONObject) = Truck(
            o.getDouble("height"), o.getDouble("width"), o.getDouble("length"), o.getDouble("weight"),
            o.getDouble("axleLoad"), o.getInt("axles"), o.getBoolean("hazmat"), o.getInt("topSpeed"),
            o.optBoolean("confirmed"),
        )
    }
}

/** Keeps a truck off roads it may only reach its end by: without this a route that starts on one goes straight on. */
fun keepOffRestricted(routeRequest: String): String {
    val request = JSONObject(routeRequest)
    val locations = request.optJSONArray("locations") ?: return routeRequest
    for (i in 0 until locations.length()) {
        locations.getJSONObject(i).put("search_filter", JSONObject().put("exclude_restricted", true))
    }
    return request.toString()
}

/** How often a route that drives into a limit is asked for again. */
const val AROUND_ROUNDS = 3
/** A limit this close to either end of a route cannot be gone around, only warned of. */
private const val END_METRES = 300.0

/** The request again, keeping away from these spots. */
fun keepingAway(routeRequest: String, spots: Collection<Geo>): String = JSONObject(routeRequest)
    .put("exclude_locations", JSONArray(spots.map { JSONObject().put("lat", it.lat).put("lon", it.lon) }))
    .toString()

/** A ban on lorries over 12 t: when it starts and ends. */
data class Ban(val from: Instant, val until: Instant)

private val Poland = ZoneId.of("Europe/Warsaw")

/** The first ban that a drive of `seconds` leaving at `start` would meet. */
fun banFor(truck: Truck, start: Instant, seconds: Double): Ban? {
    if (truck.weight <= 12) return null
    val local = start.atZone(Poland)
    val day = local.toLocalDate()
    val found = truckBan(
        day.year, day.monthValue.toUInt(), day.dayOfMonth.toUInt(), (local.hour * 60 + local.minute).toUInt(),
        ceil(seconds / 60).toLong().coerceIn(0, 30 * 24 * 60L).toUInt(),
    ) ?: return null
    fun at(minutes: UInt) = day.atStartOfDay().plusMinutes(minutes.toLong()).atZone(Poland).toInstant()
    return Ban(at(found.from), at(found.until))
}

/** The driver's vehicles and the limits fetched for them. */
class Trucks(context: Context, private val active: () -> Boolean) {
    private val prefs = context.getSharedPreferences("trucks", Context.MODE_PRIVATE)
    private val index by lazy { TruckIndex() }
    private val fetched = HashSet<String>()
    private val offline = (context.applicationContext as App).offline.store

    var all by mutableStateOf(
        runCatching {
            val saved = JSONArray(prefs.getString("all", "[]"))
            List(saved.length()) { Truck.of(saved.getJSONObject(it)) }
        }.getOrDefault(emptyList()),
    )
        private set
    var selected by mutableStateOf(prefs.getInt("selected", 0))
        private set

    /** Whether the driver is in a truck. */
    val driving get() = active()

    /** The truck being driven; null in any other vehicle or before one is entered. */
    val current: Truck? get() = if (active()) all.getOrNull(selected) else null

    private fun keep(trucks: List<Truck>, chosen: Int) {
        all = trucks
        selected = chosen.coerceIn(0, maxOf(0, trucks.lastIndex))
        prefs.edit().putString("all", JSONArray(trucks.map { it.toJson() }).toString())
            .putInt("selected", selected).apply()
    }

    fun add(preset: TruckPreset) = keep(all + preset.truck, all.size)
    fun choose(i: Int) = keep(all, i)
    fun remove(i: Int) = keep(all.filterIndexed { n, _ -> n != i }, if (selected >= i) selected - 1 else selected)

    /** A changed figure has to be confirmed again. */
    fun change(truck: Truck) = keep(
        all.mapIndexed { i, old ->
            when {
                i != selected -> old
                truck.copy(confirmed = old.confirmed) == old -> truck
                else -> truck.copy(confirmed = false)
            }
        },
        selected,
    )

    /** Fetches what is not yet held of these cells; false if some could not be had. */
    private suspend fun load(cells: List<String>): Boolean = cells.filterNot(fetched::contains).chunked(19).all { some ->
        try {
            val answer = Backend.ask("/v1/restrictions?c=${some.joinToString(",")}") { throw IOException("no node") }
            withContext(Dispatchers.Default) { index.add(answer) }.also { if (it) fetched.addAll(some) }
        } catch (unreachable: IOException) {
            // A downloaded area stands in; the cells are asked of the node again next time.
            val kept = withContext(Dispatchers.IO) { offline.limits(some) }
            kept != null && withContext(Dispatchers.Default) { kept.all(index::add) }
        }
    }

    /** The limits on a route; null if they could not all be fetched, which must not read as a clear road. */
    suspend fun check(route: List<Geo>): TruckCheck? {
        val truck = current ?: return null
        if (!load(cellsAlong(route))) return null
        return withContext(Dispatchers.Default) { index.check(route, truck.size) }
    }

    /**
     * Where the routes of an answer drive into a limit that could be gone around. The router does not know every limit
     * this index does (it ignores `maxweightrating`, which is how Polish lorry weight signs are mapped).
     */
    suspend fun blocked(answer: String): List<Geo> {
        val routes = JSONObject(answer).optJSONArray("routes") ?: return emptyList()
        return (0 until routes.length()).flatMap { i ->
            val line = decodePolyline(routes.getJSONObject(i).getString("geometry"))
            val total = line.zipWithNext(::distanceMetres).sum()
            check(line.map { Geo(it.lat, it.lon) })?.hits.orEmpty()
                .filter { it.blocks && !it.conditional && it.along > END_METRES && total - it.along > END_METRES }
                .map { it.at }
        }
    }

    /** What the warnings are to watch from here. */
    suspend fun spots(route: List<Geo>?, at: Geo, around: List<String>): List<Spot> {
        val truck = current ?: return emptyList()
        load(if (route == null) around else around + cellsAlong(route))
        return withContext(Dispatchers.Default) { index.spots(route, at, truck.size) }
    }
}
