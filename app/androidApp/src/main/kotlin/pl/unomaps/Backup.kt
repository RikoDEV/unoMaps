package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject

/* What a backup holds, and what becomes of the phone's own data when one is restored. Nothing here touches Android. */

/** The version of the file's layout. A file of a later one is refused, not guessed at. */
const val BACKUP_FORMAT = 1

/** The files of settings, each with its values by name. */
typealias Stores = Map<String, Map<String, Any>>

private enum class Holds { Flag, Number, Words, Names }

/**
 * Everything that is backed up, and as what: a file somebody else made, or a damaged one, must not leave a value the app
 * cannot read. A new setting belongs here or in [NOT_BACKED_UP]; a test looks for ones in neither.
 */
private val BACKED_UP: Map<String, Map<String, Holds>> = mapOf(
    "settings" to
        listOf("theme", "accent", "markerStyle", "markerColour", "look", "numbers").associateWith { Holds.Number } +
        listOf(
            "autoDrive", "avoidTolls", "avoidMotorways", "avoidFerries", "avoidUnpaved", "buildings", "screenOn", "share",
            "stopParked", "traffic", "carPrompt", "offlineWifi", "offlineAuto",
        ).associateWith { Holds.Flag } +
        listOf("sound", "audible", "speed", "warnings", "saved", "recent", "queries").associateWith { Holds.Words },
    "community" to listOf("nodes", "issuers", "serverList").associateWith { Holds.Words },
    "trucks" to mapOf("all" to Holds.Words, "selected" to Holds.Number),
    "trips" to mapOf("events" to Holds.Words, "record" to Holds.Flag),
    "reviews" to mapOf("reported" to Holds.Names),
)

internal val BACKED_UP_NAMES = BACKED_UP.values.flatMapTo(HashSet()) { it.keys }

/** What stays behind on purpose. */
internal val NOT_BACKED_UP = setOf(
    // Anonymous tokens and what they were spent on: in a file they would tie reports to a person.
    "wallet", "wallet.before", "claims", "stamps", "thanks",
    // Own reviews can only be changed with keys that cannot leave the phone's keystore.
    "own", "linked", "name",
    // Of the moment, or of this phone: a drive cut off, the map's last view, the pill's place on the screen.
    "drive", "driveAt", "lat", "lon", "zoom", "pillX", "pillY", "list.updated",
    // What this phone is fast enough for.
    "glass",
    // The backups' own.
    "folder", "days", "madeAt", "autoAt", "failed", "digest", "lastCopy", "autoCopies", "restored", "key", "salt", "rounds",
)

/** What a backup says, already checked. `trips` are newest first. */
class BackupData(val made: Long, val stores: Stores, val trips: List<JSONObject>) {
    val places get() = placesFromJson(stores.words("settings", "saved")).size
    val trucks get() = trucksIn(stores.words("trucks", "all")).size
    val servers get() = listOf("nodes", "issuers", "serverList").any { stores.words("community", it).isNotBlank() }
}

/** The names a file of settings may hold in a backup. */
fun backedUpIn(store: String): Set<String> = BACKED_UP.getValue(store).keys

class NotABackup : Exception()
class NewerBackup : Exception()

private fun Stores.words(store: String, name: String) = this[store]?.get(name) as? String ?: ""

/** Of all the phone's settings, those that are backed up, in an order that is always the same. */
fun backedUp(all: Map<String, Map<String, *>>): Stores = BACKED_UP.mapValues { (store, names) ->
    names.keys.mapNotNull { name -> all[store]?.get(name)?.let { name to it } }.toMap()
}

/** What is saved, without when: the same text for as long as nothing has changed. */
fun backupBody(stores: Stores, trips: List<JSONObject>): JSONObject {
    val settings = JSONObject()
    for ((store, values) in stores) {
        val kept = JSONObject()
        for ((name, value) in values) kept.put(name, if (value is Set<*>) JSONArray(value.map(Any?::toString).sorted()) else value)
        settings.put(store, kept)
    }
    return JSONObject().put("settings", settings).put("trips", JSONArray(trips))
}

fun backupText(body: JSONObject, made: Long, version: String): String =
    JSONObject().put("app", "unoMaps").put("format", BACKUP_FORMAT).put("made", made).put("version", version)
        .put("settings", body.getJSONObject("settings")).put("trips", body.getJSONArray("trips")).toString()

/** Reads a backup, leaving out whatever in it the app could not use. */
fun readBackup(text: String): BackupData {
    val file = runCatching { JSONObject(text) }.getOrNull()?.takeIf { it.optString("app") == "unoMaps" } ?: throw NotABackup()
    val format = file.optInt("format")
    if (format > BACKUP_FORMAT) throw NewerBackup()
    val settings = file.optJSONObject("settings")
    if (format < 1 || settings == null) throw NotABackup()
    val stores = BACKED_UP.mapValues { (store, names) ->
        val kept = settings.optJSONObject(store) ?: JSONObject()
        names.mapNotNull { (name, holds) ->
            val value: Any? = when (holds) {
                Holds.Flag -> kept.opt(name) as? Boolean
                Holds.Number -> kept.opt(name) as? Int
                Holds.Words -> (kept.opt(name) as? String)?.let { usable(name, it) }
                Holds.Names -> kept.optJSONArray(name)?.let { all -> List(all.length()) { all.optString(it) }.toSet() }
            }
            value?.let { name to it }
        }.toMap()
    }
    val trips = file.optJSONArray("trips") ?: JSONArray()
    val good = (0 until trips.length()).mapNotNull { i -> trips.optJSONObject(i)?.takeIf { runCatching { Trip(it) }.isSuccess } }
    return BackupData(file.optLong("made"), stores, good)
}

/** The words of a setting as the app will find them, or null where it could make nothing of them. */
private fun usable(name: String, words: String): String? = when (name) {
    "saved", "recent" -> placesToJson(placesFromJson(words).filter { it.point.lat in -90.0..90.0 && it.point.lon in -180.0..180.0 })
    "speed" -> words.takeIf { runCatching { SpeedSettings.fromJson(it) }.isSuccess }
    "warnings" -> words.takeIf { runCatching { WarningSettings.fromJson(it) }.isSuccess }
    "all" -> JSONArray(trucksIn(words).map { it.toJson() }).toString()
    "events" -> words.lineSequence().filter { line ->
        line.split(' ').let { it.size == 3 && it[0].toLongOrNull() != null && it[2].toIntOrNull() != null }
    }.joinToString("\n")
    else -> words
}

private fun trucksIn(json: String): List<Truck> = runCatching {
    val all = JSONArray(json)
    List(all.length()) { Truck.of(all.getJSONObject(it)) }
}.getOrDefault(emptyList())

/**
 * The phone's settings after a backup is restored over them. The settings become the backup's, and one it does not have
 * goes back to how the app comes. What the driver collected is added to instead, so that nothing saved since is lost.
 */
fun restored(backup: Stores, now: Stores): Stores {
    fun places(name: String) = placesFromJson(backup.words("settings", name)) to placesFromJson(now.words("settings", name))
    fun lines(store: String, name: String) =
        (now.words(store, name).lines() + backup.words(store, name).lines()).filter(String::isNotEmpty).distinct()

    val (saved, savedNow) = places("saved")
    val held = saved.map { it.list }.filter { it.single }.toSet()
    val allSaved = saved + savedNow.filterNot { mine -> mine.list in held || saved.any { it.sameSpot(mine) } }
    val (recent, recentNow) = places("recent")
    val allRecent = (recentNow + recent.filterNot { old -> recentNow.any { it.sameSpot(old) } }).take(8)

    val trucks = trucksIn(backup.words("trucks", "all"))
    val trucksNow = trucksIn(now.words("trucks", "all"))
    val chosen = (if (trucks.isEmpty()) now else backup)["trucks"]?.get("selected") as? Int ?: 0
    val allTrucks = trucks + trucksNow.filterNot { it in trucks }

    fun Stores.of(store: String) = this[store].orEmpty()
    return mapOf(
        "settings" to backup.of("settings") + mapOf(
            "saved" to placesToJson(allSaved), "recent" to placesToJson(allRecent),
            "queries" to lines("settings", "queries").take(20).joinToString("\n"),
        ),
        "community" to backup.of("community"),
        "trucks" to mapOf(
            "all" to JSONArray(allTrucks.map { it.toJson() }).toString(),
            "selected" to chosen.coerceIn(0, maxOf(0, allTrucks.lastIndex)),
        ),
        "trips" to backup.of("trips") + mapOf(
            "events" to lines("trips", "events").sortedBy { it.substringBefore(' ').toLongOrNull() ?: 0 }.takeLast(2000).joinToString("\n"),
        ),
        "reviews" to mapOf(
            "reported" to listOf(now, backup).flatMap { it.of("reviews")["reported"] as? Set<*> ?: emptySet<Any>() }.toSet(),
        ),
    )
}

/** Trips of both, newest first, each once. */
fun allTrips(one: List<JSONObject>, other: List<JSONObject>): List<JSONObject> =
    (one + other).distinctBy { it.getLong("start_ms") }.sortedByDescending { it.getLong("start_ms") }.take(TRIPS_KEPT)

/** Whether an automatic copy is due. A few hours early will do: Android runs such work when it suits the phone. */
fun backupDue(days: Int, last: Long, now: Long): Boolean =
    days > 0 && (last > now || now - last >= days * 24 * HOUR_MS - 4 * HOUR_MS)

private const val HOUR_MS = 60 * 60_000L
