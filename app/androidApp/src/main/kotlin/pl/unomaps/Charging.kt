package pl.unomaps

import android.util.Log
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** One kind of plug at a station, and how many of them. */
data class Connector(val name: String, val kw: Double?, val count: Int)

/** What Open Charge Map says of a station. Anything it has not been told is left out. */
data class Charging(
    val connectors: List<Connector>,
    val points: Int?,
    val operator: String?,
    val cost: String?,
    /** Reported out of service. Nothing here says whether a plug is free right now. */
    val down: Boolean,
    /** The day somebody last checked it, `2026-03-09`. */
    val checked: String?,
    /** Whose data this is and on what terms, which has to be shown with it. */
    val source: String,
    val licence: String?,
    val page: String,
)

/** How far from the map's own pin a station may stand and still be taken for the same one. */
private const val SAME_STATION = 100.0

private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

private fun JSONObject.title(key: String) = optJSONObject(key)?.text("Title")

private fun JSONObject.count(key: String) = optInt(key, 0).takeIf { it > 0 }

private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }

/** A station of an answer and where it stands. */
class ChargingSpot(val at: Point, val charging: Charging)

/** The stations of an answer. One without a position cannot be matched with a pin, and is left out. */
fun parseStations(json: String): List<ChargingSpot> = JSONArray(json).objects().mapNotNull { station ->
    val address = station.optJSONObject("AddressInfo") ?: return@mapNotNull null
    val at = Point(address.optDouble("Latitude"), address.optDouble("Longitude"))
    if (at.lat.isNaN() || at.lon.isNaN()) null else ChargingSpot(at, charging(station))
}

/** What is known of the station pinned at `at`: the nearest, if one is close enough to be it. */
fun stationAt(stations: List<ChargingSpot>, at: Point): Charging? = stations
    .map { it to distanceMetres(at, it.at) }
    .filter { it.second <= SAME_STATION }
    .minByOrNull { it.second }?.first?.charging

private fun charging(station: JSONObject): Charging {
    val connectors = station.optJSONArray("Connections")?.objects().orEmpty().mapNotNull { plug ->
        val name = plug.title("ConnectionType") ?: return@mapNotNull null
        Connector(name, plug.optDouble("PowerKW").takeIf { it > 0 }, plug.count("Quantity") ?: 1)
    }
        // The same plug listed twice is one line.
        .groupBy { it.name to it.kw }.map { (same, all) -> Connector(same.first, same.second, all.sumOf { it.count }) }
        .sortedByDescending { it.kw ?: 0.0 }
    val provider = station.optJSONObject("DataProvider")
    return Charging(
        connectors = connectors,
        points = station.count("NumberOfPoints"),
        // Their way of saying they do not know.
        operator = station.title("OperatorInfo")?.takeUnless { it.startsWith("(") },
        cost = station.text("UsageCost"),
        down = station.optJSONObject("StatusType")?.let { !it.isNull("IsOperational") && !it.optBoolean("IsOperational", true) } == true,
        checked = station.text("DateLastVerified")?.take(10),
        source = provider?.text("Title") ?: "Open Charge Map",
        licence = provider?.text("License"),
        page = "https://openchargemap.org/site/poi/details/${station.optLong("ID")}",
    )
}

/** A plug's name as short as it can be said: "CCS (Type 2)" is CCS, "Type 2 (Socket Only)" is Type 2. */
fun shortPlug(name: String) = name.substringBefore(" (").trim()

private suspend fun stations(query: String): List<ChargingSpot> = try {
    parseStations(Backend.ask("/v1/charging?$query") { throw IOException("no node offers it") })
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Log.i("unoMaps", "no charging details: ${error.message}")
    emptyList()
}

/** The stations within some 10 km, in one question, to mark a search's results with. */
suspend fun stationsNear(at: Point): List<ChargingSpot> = stations("near=%.2f,%.2f".format(Locale.ROOT, at.lat, at.lon))

/**
 * What is at the station pinned at `at`. Only ever through a node, which holds its operator's key: a node without one
 * offers nothing, and neither does this.
 */
suspend fun chargingAt(at: Point): Charging? =
    stationAt(stations("at=%.4f,%.4f".format(Locale.ROOT, at.lat, at.lon)), at)
