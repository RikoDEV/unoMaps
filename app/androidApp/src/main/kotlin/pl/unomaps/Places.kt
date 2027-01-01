package pl.unomaps

import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Point(val lat: Double, val lon: Double)

data class Place(
    val name: String,
    val detail: String,
    val point: Point,
    val hours: String? = null,
    val phone: String? = null,
    val website: String? = null,
    /** The OpenStreetMap tag, such as `amenity=fuel`, which says what mark it gets; empty where nothing says. */
    val kind: String = "",
    /** A few more of its tags, by the names in `EXTRA_TAGS`; `osm` says which object it is, as "node/123". */
    val extras: Map<String, String> = emptyMap(),
)

/** What else is kept of a place's tags, to show on its page and to narrow a search by. */
private val EXTRA_TAGS = listOf(
    "cuisine", "takeaway", "delivery", "outdoor_seating", "wheelchair", "internet_access", "brand", "wikipedia", "wikidata",
    "wikimedia_commons", "image",
)

/** `filter` is an Overpass tag filter; `tags` says the same to Photon. */
enum class Category(
    val label: Int, val icon: Int, val filter: String, val tags: List<String>,
    /** Offered to truck drivers only. */
    val truck: Boolean = false,
) {
    Fuel(R.string.category_fuel, R.drawable.ic_fuel, "[\"amenity\"=\"fuel\"]", listOf("amenity:fuel")),
    Parking(R.string.category_parking, R.drawable.ic_parking, "[\"amenity\"=\"parking\"][\"access\"!=\"private\"]", listOf("amenity:parking")),
    Charging(R.string.category_charging, R.drawable.ic_charging, "[\"amenity\"=\"charging_station\"]", listOf("amenity:charging_station")),
    Food(
        R.string.category_food, R.drawable.ic_food,
        "[\"amenity\"~\"^(restaurant|fast_food|cafe)$\"]",
        listOf("amenity:restaurant", "amenity:fast_food", "amenity:cafe"),
    ),
    Atm(R.string.category_atm, R.drawable.ic_atm, "[\"amenity\"=\"atm\"]", listOf("amenity:atm")),
    Pharmacy(R.string.category_pharmacy, R.drawable.ic_pharmacy, "[\"amenity\"=\"pharmacy\"]", listOf("amenity:pharmacy")),
    Workshop(R.string.category_workshop, R.drawable.ic_workshop, "[\"shop\"=\"car_repair\"]", listOf("shop:car_repair")),
    TruckParking(
        R.string.category_truck_parking, R.drawable.ic_parking,
        "[\"amenity\"=\"parking\"][\"hgv\"~\"^(yes|designated)$\"]", listOf("highway:rest_area", "highway:services"), true,
    ),
    TruckFuel(
        R.string.category_truck_fuel, R.drawable.ic_fuel,
        "[\"amenity\"=\"fuel\"][\"hgv\"~\"^(yes|designated)$\"]", listOf("amenity:fuel"), true,
    ),
}

fun distanceMetres(a: Point, b: Point): Double {
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val h = sin(dLat / 2).pow(2) +
        cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
    return 2 * 6_371_000 * asin(sqrt(h))
}

fun formatDistance(metres: Double, locale: Locale = Locale.getDefault()): String = when {
    metres < 1000 -> "${(metres / 10).roundToInt() * 10} m"
    metres < 10_000 -> String.format(locale, "%.1f km", metres / 1000)
    else -> "${(metres / 1000).roundToInt()} km"
}

private fun JSONObject.text(key: String): String? = optString(key).trim().ifEmpty { null }

/** Where there are no streets, houses are numbered by the village: a number is never told of on its own. */
private fun address(street: String?, number: String?, city: String?, village: String? = null): String {
    val road = street ?: village ?: city.takeIf { number != null }
    val line = road?.let { listOfNotNull(it, number).joinToString(" ") }
    return listOfNotNull(line, city?.takeIf { it != road }).joinToString(", ")
}

/** The tags that say what a thing is, the first that applies; the importer of the offline lists goes by the same. */
private val KINDS = listOf(
    "amenity", "shop", "tourism", "leisure", "office", "historic", "craft", "healthcare", "railway", "aeroway", "highway",
)

/** Photon answers with GeoJSON; anything without a point is skipped. */
fun parsePhoton(json: String, dropRepeats: Boolean = true): List<Place> {
    val features = JSONObject(json).getJSONArray("features")
    return (0 until features.length()).mapNotNull { i ->
        val feature = features.getJSONObject(i)
        val at = feature.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
        val p = feature.optJSONObject("properties") ?: return@mapNotNull null
        val street = p.text("street")
        val number = p.text("housenumber")
        val city = p.text("city")
        val name = p.text("name") ?: address(street, number, city).ifEmpty { return@mapNotNull null }
        val detail = if (p.text("name") == null) p.text("country").orEmpty()
        else address(street, number, city).ifEmpty { listOfNotNull(p.text("state"), p.text("country")).joinToString(", ") }
        val kind = p.text("osm_key")?.let { key -> p.text("osm_value")?.let { "$key=$it" } }.orEmpty()
        val type = mapOf("N" to "node", "W" to "way", "R" to "relation")[p.text("osm_type")]
        val extras = type?.let { t -> p.text("osm_id")?.let { mapOf("osm" to "$t/$it") } }.orEmpty()
        Place(name, detail, Point(at.getDouble(1), at.getDouble(0)), kind = kind, extras = extras)
        // One building is often mapped as several objects that read the same in a list.
    }.let { places -> if (dropRepeats) places.distinctBy { it.name to it.detail } else places }
}

/** The town that the first place of an answer lies in, else its district; null if it says neither. */
fun parseTown(json: String): String? {
    val p = JSONObject(json).getJSONArray("features").optJSONObject(0)?.optJSONObject("properties") ?: return null
    return p.text("city") ?: p.text("county") ?: p.text("name")
}

private fun extras(element: JSONObject, tags: JSONObject): Map<String, String> = buildMap {
    if (element.has("id")) element.text("type")?.let { put("osm", "$it/${element.getLong("id")}") }
    EXTRA_TAGS.forEach { key -> tags.text(key)?.let { put(key, it) } }
    (tags.text("website:menu") ?: tags.text("contact:menu") ?: tags.text("menu:url"))?.let { put("menu", it) }
}

/** Overpass elements: nodes carry lat/lon, ways and relations a `center`. Nearest first. */
fun parseOverpass(json: String, unnamed: String, from: Point): List<Place> {
    val elements = JSONObject(json).getJSONArray("elements")
    return (0 until elements.length()).mapNotNull { i ->
        val element = elements.getJSONObject(i)
        val at = element.optJSONObject("center") ?: element
        if (!at.has("lat")) return@mapNotNull null
        val tags = element.optJSONObject("tags") ?: JSONObject()
        Place(
            name = tags.text("name") ?: tags.text("brand") ?: tags.text("operator") ?: unnamed,
            detail = address(
                tags.text("addr:street"), tags.text("addr:housenumber"), tags.text("addr:city"), tags.text("addr:place"),
            ),
            point = Point(at.getDouble("lat"), at.getDouble("lon")),
            hours = tags.text("opening_hours"),
            phone = tags.text("phone") ?: tags.text("contact:phone"),
            website = tags.text("website") ?: tags.text("contact:website"),
            kind = KINDS.firstNotNullOfOrNull { key -> tags.text(key)?.let { "$key=$it" } }.orEmpty(),
            extras = extras(element, tags),
        )
    }.sortedBy { distanceMetres(from, it.point) }
}

fun parseAhead(json: String, unnamed: (AheadKind) -> String): List<Sight> {
    val answer = JSONObject(json)
    // Overpass reports running out of time as success, with only part of the answer or none of it.
    check("runtime error" !in answer.optString("remark")) { answer.optString("remark") }
    val elements = answer.getJSONArray("elements")
    return (0 until elements.length()).mapNotNull { i ->
        val element = elements.getJSONObject(i)
        val at = element.optJSONObject("center") ?: element
        if (!at.has("lat")) return@mapNotNull null
        val tags = element.optJSONObject("tags") ?: JSONObject()
        val kind = when {
            tags.optString("amenity") == "fuel" -> AheadKind.Fuel
            tags.optString("barrier") == "toll_booth" || tags.optString("highway") == "toll_gantry" -> AheadKind.Toll
            else -> AheadKind.Rest
        }
        val name = tags.text("name") ?: tags.text("brand") ?: tags.text("operator") ?: unnamed(kind)
        Sight(kind, Place(name, "", Point(at.getDouble("lat"), at.getDouble("lon"))))
    }
}

private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

/** Coordinates leave the phone rounded: about 1 km for search bias, 100 m for nearby. */
private fun round(value: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", value)

internal suspend fun http(url: String, form: String? = null, timeout: Int = 15_000, json: Boolean = false): String = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = timeout
        connection.setRequestProperty("User-Agent", "unoMaps-dev")
        if (form != null) {
            connection.doOutput = true
            if (json) connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(form.toByteArray()) }
        }
        check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
        connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }
}

object PlaceApi {
    private suspend fun photon(path: String, direct: String, query: String): String =
        Backend.ask("$path?$query") { http("${BuildConfig.PHOTON_URL}/$direct?$query") }

    /** When nobody answers, the places downloaded with the areas do, if there are any. */
    private suspend fun <T> orHeld(held: suspend () -> T, online: suspend () -> T): T = try {
        online()
    } catch (unreachable: IOException) {
        if (PlaceIndex.holdsAny()) held() else throw unreachable
    }

    suspend fun search(query: String, near: Point): List<Place> = orHeld({ PlaceIndex.search(query, near) }) {
        val bias = "lat=${round(near.lat, 2)}&lon=${round(near.lon, 2)}"
        parsePhoton(photon("/v1/search", "api", "q=${enc(query)}&limit=10&$bias"))
    }

    /**
     * What a search asks for: places of a kind where the words name one, near the town they go on to name if any,
     * and otherwise whatever is called that. Best answers first.
     *
     * The places of a kind come from a slower service, so `early` is given what is merely called that while they are
     * on their way.
     */
    suspend fun find(query: String, near: Point, unnamed: String, early: (List<Place>) -> Unit = {}): List<Place> = coroutineScope {
        found(query, near, unnamed, early)
    }

    private suspend fun CoroutineScope.found(
        query: String, near: Point, unnamed: String, early: (List<Place>) -> Unit,
    ): List<Place> {
        val asked = readQuery(query) ?: return named(query, near)
        val centre = if (asked.where.isEmpty()) {
            near
        } else {
            // Not a town, then: the words are a name that happens to begin like a kind of place.
            search(asked.where, near).firstOrNull { it.kind.startsWith("place=") }?.point ?: return named(query, near)
        }
        val slow = async { ofType(asked.type, centre, unnamed) }
        // What merely has the word in its name comes after what is of the kind.
        val also = if (asked.where.isEmpty()) named(query, centre) else emptyList()
        if (!slow.isCompleted && also.isNotEmpty()) early(also)
        val kind = slow.await()
        return (kind + also.filter { other -> kind.none { distanceMetres(it.point, other.point) < 40 } }).take(60)
    }

    private suspend fun named(query: String, near: Point): List<Place> = orHeld({ PlaceIndex.search(query, near) }) {
        val bias = "lat=${round(near.lat, 2)}&lon=${round(near.lon, 2)}"
        parsePhoton(photon("/v1/search", "api", "q=${enc(query)}&limit=20&$bias"))
    }

    /** Nearest first, within 3 km, then 15 km if that found little. */
    private suspend fun ofType(type: PlaceType, near: Point, unnamed: String): List<Place> = try {
        var found = emptyList<Place>()
        for (radius in listOf(3_000, 15_000)) {
            val where = "(around:$radius,${round(near.lat, 3)},${round(near.lon, 3)})"
            val answer = overpass("[out:json][timeout:8];nwr${type.filter}$where;out center tags 200;")
            // Running out of time comes back as success with nothing or a part in it.
            check("runtime error" !in JSONObject(answer).optString("remark")) { "the map database ran out of time" }
            found = parseOverpass(answer, unnamed, near)
            Log.d("unoMaps", "${found.size} by kind within $radius m")
            if (found.size >= 8) break
        }
        found.take(50)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        Log.w("unoMaps", "no places by kind, only by name", failed)
        // Without Overpass: what is downloaded, else what the search server has of that tag. It knows no cuisines,
        // so for those only the names that say so are left.
        when {
            PlaceIndex.holdsAny() -> PlaceIndex.ofType(type, near)
            type.key == "cuisine" -> named(type.values.first().replace('_', ' '), near)
            else -> tagged(type.values.map { "${type.key}:$it" }, near, unnamed)
        }
    }

    private suspend fun overpass(query: String): String {
        val form = "data=${enc(query)}"
        return Backend.ask("/v1/nearby", form, "application/x-www-form-urlencoded") {
            http(BuildConfig.OVERPASS_URL, form, timeout = 8_000)
        }
    }

    /**
     * The rest of what the map says about a place found by its name only: hours, phone and so on. The place as it was
     * where that cannot be had.
     */
    suspend fun details(place: Place): Place {
        val (type, id) = place.extras["osm"]?.split('/')?.takeIf { it.size == 2 } ?: return place
        if (place.hours != null || id.toLongOrNull() == null || type !in listOf("node", "way", "relation")) return place
        return try {
            val found = parseOverpass(overpass("[out:json][timeout:6];$type($id);out center tags;"), place.name, place.point)
                .firstOrNull() ?: return place
            place.copy(
                hours = found.hours, phone = found.phone ?: place.phone, website = found.website ?: place.website,
                extras = place.extras + found.extras, detail = place.detail.ifEmpty { found.detail },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            place
        }
    }

    suspend fun reverse(point: Point): Place? = orHeld({ PlaceIndex.at(point) }) {
        parsePhoton(photon("/v1/reverse", "reverse", "lat=${round(point.lat, 5)}&lon=${round(point.lon, 5)}")).firstOrNull()
    }

    suspend fun town(point: Point): String? = orHeld({ PlaceIndex.town(point) }) {
        parseTown(photon("/v1/reverse", "reverse", "lat=${round(point.lat, 3)}&lon=${round(point.lon, 3)}"))
    }

    /**
     * Overpass knows opening hours and phone numbers, but its public server is often slow.
     * If it does not answer quickly, Photon gives names and positions instead.
     */
    suspend fun nearby(category: Category, near: Point, unnamed: String): List<Place> = try {
        nearbyDetailed(category, near, unnamed)
    } catch (slow: IOException) {
        nearbyPlain(category, near, unnamed)
    } catch (refused: IllegalStateException) {
        nearbyPlain(category, near, unnamed)
    }

    private suspend fun nearbyPlain(category: Category, near: Point, unnamed: String): List<Place> =
        orHeld({ PlaceIndex.near(category, near).map { if (it.name.isEmpty()) it.copy(name = unnamed) else it } }) {
            photonNearby(category, near, unnamed)
        }

    private suspend fun photonNearby(category: Category, near: Point, unnamed: String): List<Place> =
        tagged(category.tags, near, unnamed)

    /** What the search server has near a point with any of these tags, the nearest first. */
    private suspend fun tagged(wanted: List<String>, near: Point, unnamed: String): List<Place> {
        val tags = wanted.joinToString("") { "&osm_tag=${enc(it)}" }
        val where = "lat=${round(near.lat, 3)}&lon=${round(near.lon, 3)}&radius=10&limit=50"
        return parsePhoton(photon("/v1/reverse", "reverse", where + tags), dropRepeats = false)
            .map { if (it.name == it.detail) it.copy(name = unnamed) else it }
            .sortedBy { distanceMetres(near, it.point) }
    }

    /**
     * Places of one kind within 500 m of the road ahead, the nearest along it first. Without Overpass, what Photon finds
     * around a few spots on the way.
     */
    suspend fun alongRoute(category: Category, line: List<Point>, unnamed: String): List<Place> {
        val found = try {
            val where = line.joinToString(",") { "${round(it.lat, 3)},${round(it.lon, 3)}" }
            val form = "data=${enc("[out:json][timeout:8];nwr${category.filter}(around:500,$where);out center tags 200;")}"
            val answer = Backend.ask("/v1/nearby", form, "application/x-www-form-urlencoded") {
                http(BuildConfig.OVERPASS_URL, form, timeout = 10_000)
            }
            parseOverpass(answer, unnamed, line.first())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            val spots = line.filterIndexed { i, _ -> i % (line.size / 4).coerceAtLeast(1) == 0 }
            spots.flatMap { nearbyPlain(category, it, unnamed) }.distinctBy { it.point }
        }
        return found.map { it to onLine(line, it.point) }
            .filter { it.second.off <= 700 }
            .sortedBy { it.second.along }
            .map { it.first }
            .take(50)
    }

    /**
     * Filling stations, rest areas and toll gates near the road ahead, in one question. Without Overpass only the
     * filling stations, which Photon can give.
     */
    suspend fun roadAhead(line: List<Point>, truck: Boolean, unnamed: (AheadKind) -> String): List<Sight> {
        val fuel = if (truck) Category.TruckFuel else Category.Fuel
        return try {
            val where = line.joinToString(",") { "${round(it.lat, 3)},${round(it.lon, 3)}" }
            val parking = if (truck) "nwr${Category.TruckParking.filter}(around:500,$where);" else ""
            // Nobody is waiting on this one, and it is the heaviest question the app asks.
            val query = "[out:json][timeout:20];(nwr${fuel.filter}(around:500,$where);" +
                "nwr[\"highway\"~\"^(rest_area|services)$\"](around:500,$where);$parking" +
                "node[\"barrier\"=\"toll_booth\"](around:100,$where);" +
                "node[\"highway\"=\"toll_gantry\"](around:100,$where););out center tags 300;"
            val form = "data=${enc(query)}"
            val answer = Backend.ask("/v1/nearby", form, "application/x-www-form-urlencoded") {
                http(BuildConfig.OVERPASS_URL, form, timeout = 25_000)
            }
            parseAhead(answer, unnamed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "only filling stations for this stretch", failed)
            alongRoute(fuel, line, unnamed(AheadKind.Fuel)).map { Sight(AheadKind.Fuel, it) }
        }
    }

    /** Looks within 2 km, then 10 km if that found little. */
    private suspend fun nearbyDetailed(category: Category, near: Point, unnamed: String): List<Place> {
        var found = emptyList<Place>()
        for (radius in listOf(2_000, 10_000)) {
            val query = "[out:json][timeout:8];nwr${category.filter}" +
                "(around:$radius,${round(near.lat, 3)},${round(near.lon, 3)});out center tags 500;"
            val form = "data=${enc(query)}"
            val answer = Backend.ask("/v1/nearby", form, "application/x-www-form-urlencoded") {
                http(BuildConfig.OVERPASS_URL, form, timeout = 8_000)
            }
            found = parseOverpass(answer, unnamed, near)
            if (found.size >= 5) break
        }
        return found.take(50)
    }
}
