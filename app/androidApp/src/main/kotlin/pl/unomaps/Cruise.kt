package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject

// Driving without a route: which road the car is on, worked out from where it has just been.

/** The road under the car: its signed limit if it has one, what kind it is, and its name. */
data class Matched(
    val signed: Int?, val road: Road, val name: String?, val line: List<Point> = emptyList(), val way: Long? = null,
    /** Its numbers, as on its signs. */
    val sign: RoadSign? = null,
)

/** Further than this from every road, the car is in a car park or on something the map lacks. */
private const val OFF_ROAD = 30.0

/**
 * The last few places the car has been, far enough apart to show its direction. A jump starts over, since the road
 * between the two ends of a gap is anyone's guess.
 */
fun extend(trail: List<Point>, point: Point): List<Point> {
    val last = trail.lastOrNull() ?: return listOf(point)
    val moved = distanceMetres(last, point)
    return when {
        moved < 8 -> trail
        moved > 300 -> listOf(point)
        else -> (trail + point).takeLast(10)
    }
}

/** Degrees clockwise from north, going from `from` to `to`. */
fun heading(from: Point, to: Point): Double {
    val east = (to.lon - from.lon) * kotlin.math.cos(Math.toRadians(from.lat))
    return (Math.toDegrees(kotlin.math.atan2(east, to.lat - from.lat)) + 360) % 360
}

/**
 * What to ask the road by: the way come, or before there is one, the only point there is. The server takes no fewer
 * than two, but the same one twice will do, and from a car on the move one behind it tells the direction.
 */
fun asking(trail: List<Point>, bearing: Double?): List<Point> {
    val only = trail.singleOrNull() ?: return trail
    if (bearing == null) return listOf(only, only)
    val back = Math.toRadians(bearing + 180)
    val lat = only.lat + 15 * kotlin.math.cos(back) / 111_195
    val lon = only.lon + 15 * kotlin.math.sin(back) / (111_195 * kotlin.math.cos(Math.toRadians(only.lat)))
    return listOf(Point(lat, lon), only)
}

/** Further from the line of the known road than positions commonly stray: the car has turned off it. */
private const val TURNED_OFF = 12.0

/**
 * Metres to drive before asking about the road again. Along a known road its limit seldom changes; off its line, or
 * with no road known, each new point may tell.
 */
fun askEvery(known: Matched?, point: Point): Double =
    if (known == null || snapToRoad(point, known.line, TURNED_OFF) === point) 8.0 else 30.0

fun matchRequest(trail: List<Point>): String = JSONObject()
    .put("shape", JSONArray(trail.map { JSONObject().put("lat", it.lat).put("lon", it.lon) }))
    .put("costing", "auto")
    .put("shape_match", "map_snap")
    .put(
        "filters",
        JSONObject().put("action", "include").put(
            "attributes",
            JSONArray(
                listOf(
                    "shape", "edge.way_id", "edge.speed_limit", "edge.road_class", "edge.density", "edge.use", "edge.lane_count", "edge.names",
                    "matched.edge_index", "matched.type", "matched.distance_from_trace_point",
                ) + SIGN_ATTRIBUTES,
            ),
        ),
    )
    .toString()

/** The road of the newest point, or null if it could not be placed on one. */
fun parseMatch(response: String): Matched? {
    val json = JSONObject(response)
    val points = json.optJSONArray("matched_points") ?: return null
    val last = points.optJSONObject(points.length() - 1) ?: return null
    if (last.optString("type") == "unmatched" || last.optDouble("distance_from_trace_point", 0.0) > OFF_ROAD) return null
    val edge = json.optJSONArray("edges")?.optJSONObject(last.optInt("edge_index", -1)) ?: return null
    return Matched(
        // A road without a limit says "unlimited" or nothing at all.
        edge.optInt("speed_limit").takeIf { it in 1..200 },
        roadOf(edge),
        edge.optJSONArray("names")?.optString(0)?.takeIf { it.isNotBlank() },
        json.optString("shape").takeIf { it.isNotEmpty() }?.let(::decodePolyline).orEmpty(),
        edge.optLong("way_id").takeIf { it > 0 },
        sign = signOf(json, edge),
    )
}
