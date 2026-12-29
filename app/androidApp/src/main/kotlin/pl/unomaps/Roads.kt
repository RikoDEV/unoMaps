package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject

/** A piece of the route and what kind of road it is. */
data class Stretch(
    val points: List<Point>, val road: Road, val signal: Boolean = false, val way: Long? = null, val name: String? = null,
    /** Its numbers, as on its signs. */
    val sign: RoadSign? = null,
)

/** The routing server's compact line format, with six decimal places. */
fun decodePolyline(encoded: String): List<Point> {
    val out = ArrayList<Point>()
    var i = 0
    var lat = 0
    var lon = 0
    // Null where the line stops in the middle of a number: what came before it is still good.
    fun next(): Int? {
        var shift = 0
        var result = 0
        do {
            val b = (encoded.getOrNull(i++) ?: return null).code - 63
            result = result or ((b and 31) shl shift)
            shift += 5
        } while (b >= 32)
        return if (result and 1 == 1) (result shr 1).inv() else result shr 1
    }
    while (i < encoded.length) {
        lat += next() ?: break
        lon += next() ?: break
        out.add(Point(lat / 1e6, lon / 1e6))
    }
    return out
}

/** Cuts a route into pieces short enough for the server, each starting where the last one ended. */
fun pieces(route: List<Point>, metres: Double): List<List<Point>> {
    if (route.size < 2) return emptyList()
    val out = ArrayList<List<Point>>()
    var piece = arrayListOf(route.first())
    var length = 0.0
    for (point in route.drop(1)) {
        length += distanceMetres(piece.last(), point)
        piece.add(point)
        if (length > metres) {
            out.add(piece)
            piece = arrayListOf(point)
            length = 0.0
        }
    }
    if (piece.size > 1) out.add(piece)
    return out
}

fun roadRequest(piece: List<Point>): String = JSONObject()
    .put("shape", JSONArray(piece.map { JSONObject().put("lat", it.lat).put("lon", it.lon) }))
    .put("costing", "auto")
    .put("shape_match", "map_snap")
    .put(
        "filters",
        JSONObject().put("action", "include").put(
            "attributes",
            JSONArray(
                listOf(
                    "shape", "edge.way_id", "edge.road_class", "edge.density", "edge.use", "edge.lane_count", "edge.begin_shape_index",
                    "edge.end_shape_index", "edge.traffic_signal", "edge.names",
                ) + SIGN_ATTRIBUTES,
            ),
        ),
    )
    .toString()

/** A number, as "719" or "S7", is not a street's name. */
private val NAME = Regex("\\p{L}{3}")

/** The road an edge of the routing server's answer describes. */
fun roadOf(edge: JSONObject): Road {
    val names = edge.optJSONArray("names")
    return Road(
        edge.optString("road_class"), edge.optInt("density"), edge.optString("use"), edge.optInt("lane_count"),
        street = names != null && (0 until names.length()).any { NAME.containsMatchIn(names.optString(it)) },
    )
}

fun parseRoads(response: String): List<Stretch> {
    val json = JSONObject(response)
    val shape = decodePolyline(json.getString("shape"))
    val edges = json.getJSONArray("edges")
    return (0 until edges.length()).mapNotNull { i ->
        val edge = edges.getJSONObject(i)
        val begin = edge.getInt("begin_shape_index")
        val end = edge.getInt("end_shape_index")
        // A piece that points outside its own line says nothing about where it is.
        if (begin < 0 || begin > end || end >= shape.size) return@mapNotNull null
        Stretch(
            shape.subList(begin, end + 1),
            roadOf(edge),
            edge.optBoolean("traffic_signal"),
            edge.optLong("way_id").takeIf { it > 0 },
            edge.optJSONArray("names")?.optString(0)?.takeIf { it.isNotBlank() },
            sign = signOf(json, edge),
        )
    }
}

/** Distance from `p` to the line from `a` to `b`, treating the few hundred metres around as flat. */
private fun toSegment(p: Point, a: Point, b: Point): Double {
    val k = kotlin.math.cos(Math.toRadians(p.lat))
    val ax = (a.lon - p.lon) * k
    val ay = a.lat - p.lat
    val dx = (b.lon - a.lon) * k
    val dy = b.lat - a.lat
    val along = if (dx == 0.0 && dy == 0.0) 0.0 else (-(ax * dx + ay * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
    return kotlin.math.hypot(ax + along * dx, ay + along * dy) * 111_195
}

/** The road under `point`, if it is on one of these stretches. */
fun roadAt(stretches: List<Stretch>, point: Point): Road? = stretchAt(stretches, point)?.road

/**
 * The name of the road at `point` of a route, or null where it has none. A step of the route has one name for
 * all the roads it runs along, so its name `step` is only for where the road itself is not known.
 */
fun nameAt(stretches: List<Stretch>, point: Point, step: String?): String? =
    stretchAt(stretches, point).let { if (it != null) it.name else step?.takeIf(String::isNotBlank) }

/** The stretch nearest to `point`, if one is near enough for the car to be on it. */
fun stretchAt(stretches: List<Stretch>, point: Point): Stretch? {
    var best: Stretch? = null
    var near = 30.0
    for (stretch in stretches) {
        // Skips stretches that cannot be close, without measuring every segment of them.
        if (kotlin.math.abs(stretch.points.first().lat - point.lat) > 0.2) continue
        for (i in 0 until stretch.points.lastIndex) {
            val distance = toSegment(point, stretch.points[i], stretch.points[i + 1])
            if (distance < near) {
                near = distance
                best = stretch
            }
        }
    }
    return best
}

/** Where the traffic lights stand, one per junction: a wide crossing has several in the map within a few metres. */
fun signals(roads: List<Stretch>): List<Point> = roads.filter { it.signal }.map { it.points.last() }
    .fold(emptyList()) { kept, point -> if (kept.any { distanceMetres(it, point) < 40 }) kept else kept + point }

/**
 * `point` moved sideways onto `line`, if it is within `within` metres of it; else as it was. The line's two ends are
 * carried straight on, so that a point a little past what was matched is not pulled back to the end.
 */
fun snapToRoad(point: Point, line: List<Point>, within: Double = 30.0): Point {
    var best = point
    var near = within
    val k = kotlin.math.cos(Math.toRadians(point.lat))
    for (i in 0 until line.lastIndex) {
        val a = line[i]
        val b = line[i + 1]
        val ax = (a.lon - point.lon) * k
        val ay = a.lat - point.lat
        val dx = (b.lon - a.lon) * k
        val dy = b.lat - a.lat
        if (dx == 0.0 && dy == 0.0) continue
        val t = (-(ax * dx + ay * dy) / (dx * dx + dy * dy))
            .coerceAtLeast(if (i == 0) Double.NEGATIVE_INFINITY else 0.0)
            .coerceAtMost(if (i == line.lastIndex - 1) Double.POSITIVE_INFINITY else 1.0)
        val off = kotlin.math.hypot(ax + t * dx, ay + t * dy) * 111_195
        if (off < near) {
            near = off
            best = Point(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
        }
    }
    return best
}
