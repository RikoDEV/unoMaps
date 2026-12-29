package pl.unomaps

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import uniffi.unomaps_core.TripFix
import uniffi.unomaps_core.TripRecorder
import java.io.File
import kotlin.math.roundToInt

/** Trips kept at most; the oldest go first. */
const val TRIPS_KEPT = 500

/** One drive, as the core's recorder hands it out. */
class Trip(val json: JSONObject) {
    val start = json.getLong("start_ms")
    val end = json.getLong("end_ms")
    val metres = json.getDouble("metres")
    val topKmh = json.getDouble("top_kmh")
    val knownMetres = json.getDouble("known_metres")
    val brakes = json.getInt("brakes")
    val accelerations = json.getInt("accelerations")
    val corners = json.getInt("corners")
    val from: String? = if (json.isNull("from")) null else json.getString("from")
    val to: String? = if (json.isNull("to")) null else json.getString("to")
    val speedingPoints = json.getInt("speeding_points")
    val brakingPoints = json.getInt("braking_points")
    val accelerationPoints = json.getInt("acceleration_points")
    val corneringPoints = json.getInt("cornering_points")
    val score = json.getInt("score")
    val seconds get() = (end - start) / 1000.0
    val path: List<Point> = json.optJSONArray("path")?.let { all ->
        List(all.length()) { all.getJSONArray(it).let { at -> Point(at.getDouble(0), at.getDouble(1)) } }
    }.orEmpty()

    /** What happened from a moment before it to a while after: trips are further apart than that. */
    fun covers(at: Long) = at in start - 60_000..end + 4 * 60_000
}

/** Thanks for a report of one's own, and for one that was only confirmed. */
const val THANKED = "thanked"
const val HELPED = "helped"

/** What was reported, and what thanks came back, by when it was done: counted with the trip it happened on. */
class TripEvents(context: Context) {
    private val prefs = context.getSharedPreferences("trips", Context.MODE_PRIVATE)

    class Event(val at: Long, val what: String, val count: Int)

    fun all(): List<Event> = prefs.getString("events", "")!!.lineSequence().filter { it.isNotEmpty() }.map {
        val (at, what, count) = it.split(' ')
        Event(at.toLong(), what, count.toInt())
    }.toList()

    private fun keep(events: List<Event>) = prefs.edit()
        .putString("events", events.takeLast(2000).joinToString("\n") { "${it.at} ${it.what} ${it.count}" }).apply()

    /** `what` is a report's kind, [THANKED] or [HELPED]. */
    fun add(what: String, at: Long = System.currentTimeMillis(), count: Int = 1) {
        if (prefs.getBoolean("record", true)) keep(all() + Event(at, what, count))
    }

    fun forget(which: (Event) -> Boolean) = keep(all().filterNot(which))
}

/** The score of several trips together: longer ones count for more. */
fun overallScore(trips: List<Trip>): Int? = trips.sumOf { it.metres }.takeIf { it > 0 }?.let { all ->
    (trips.sumOf { it.score * it.metres } / all).roundToInt()
}

/** The trips in a file, newest first; none where it is missing or damaged. */
fun readTrips(file: File): List<JSONObject> = runCatching {
    val all = JSONArray(file.readText())
    List(all.length()) { all.getJSONObject(it) }
}.getOrDefault(emptyList())

/** Written beside and then put in place, so that a backup never reads half of it. */
fun storeTrips(file: File, all: List<JSONObject>) {
    val fresh = File(file.path + ".new")
    fresh.writeText(JSONArray(all).toString())
    if (!fresh.renameTo(file)) throw java.io.IOException("trips not stored")
}

/** The driver's trips, in the app's own files and in the backups the driver makes, nowhere else. */
class TripLog(context: Context) {
    private val prefs = context.getSharedPreferences("trips", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "trips.json")
    private val unfinished = File(context.filesDir, "trip-now.json")
    private var written = 0L
    private val log = TripEvents(context)
    private val recorder by lazy { TripRecorder(unfinished.takeIf { it.exists() }?.readText()) }

    var recording by mutableStateOf(prefs.getBoolean("record", true))
        private set

    /** Newest first, the one going on among them once it is long enough. */
    var trips by mutableStateOf(emptyList<Trip>())
        private set

    var events by mutableStateOf(emptyList<TripEvents.Event>())
        private set

    fun record(on: Boolean) {
        recording = on
        prefs.edit().putBoolean("record", on).apply()
        // What was going on is dropped, not finished later behind the driver's back.
        if (!on) {
            recorder.discard()
            unfinished.delete()
            load()
        }
    }

    fun fix(point: Point, kmh: Double, course: Double, accuracy: Double, limit: Int?, road: String?) {
        if (!recording) return
        val now = System.currentTimeMillis()
        val fix = TripFix(now.toULong(), point.lat, point.lon, kmh, course, accuracy, limit?.toUInt(), road)
        recorder.onFix(fix)?.let(::keep)
        if (now - written > 15_000) save()
    }

    fun save() {
        if (!recording) return
        written = System.currentTimeMillis()
        unfinished.writeText(recorder.save())
    }

    private fun stored(): List<JSONObject> = readTrips(file)

    private fun store(all: List<JSONObject>) = storeTrips(file, all)

    private fun keep(trip: String) = store((listOf(JSONObject(trip)) + stored()).take(TRIPS_KEPT))

    /** Reads the trips again, finishing one that has stood long enough. */
    fun load() {
        recorder.close(System.currentTimeMillis().toULong())?.let {
            keep(it)
            save()
        }
        val going = recorder.current()?.let(::JSONObject)
        trips = (listOfNotNull(going) + stored()).map(::Trip)
        events = log.all()
    }

    fun delete(trip: Trip) {
        if (recorder.current()?.let { JSONObject(it).getLong("start_ms") } == trip.start) {
            recorder.discard()
            unfinished.delete()
        }
        store(stored().filterNot { it.getLong("start_ms") == trip.start })
        log.forget { trip.covers(it.at) }
        load()
    }

    fun clear() {
        recorder.discard()
        unfinished.delete()
        file.delete()
        log.forget { true }
        load()
    }
}
