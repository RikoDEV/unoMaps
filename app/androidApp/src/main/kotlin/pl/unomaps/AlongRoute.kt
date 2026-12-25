package pl.unomaps

import kotlin.math.cos

/** How far ahead of the car a search along the route looks. */
const val SEARCH_AHEAD = 60_000.0

/** Points a search line may have: the question has to stay small. */
private const val LINE_POINTS = 60

/**
 * Where `p` lies against a line: how far along it the nearest `spot` is and how far off, both in metres, and whether
 * that is to the right going along it.
 */
data class OnLine(val along: Double, val off: Double, val spot: Point, val right: Boolean)

fun onLine(line: List<Point>, p: Point): OnLine {
    val start = line.firstOrNull() ?: return OnLine(0.0, Double.MAX_VALUE, p, false)
    var best = OnLine(0.0, distanceMetres(start, p), start, false)
    var gone = 0.0
    for ((a, b) in line.zipWithNext()) {
        val length = distanceMetres(a, b)
        val (at, off) = nearest(p, a, b)
        if (off < best.off) {
            val spot = Point(a.lat + at * (b.lat - a.lat), a.lon + at * (b.lon - a.lon))
            // The sign of the cross product, east and north being the axes.
            val right = (b.lon - a.lon) * (p.lat - a.lat) < (b.lat - a.lat) * (p.lon - a.lon)
            best = OnLine(gone + at * length, off, spot, right)
        }
        gone += length
    }
    return best
}

/** The share of the way from `a` to `b` closest to `p`, and the metres from there to `p`; flat ground is close enough. */
private fun nearest(p: Point, a: Point, b: Point): Pair<Double, Double> {
    val shrink = cos(Math.toRadians(a.lat))
    val x = (p.lon - a.lon) * shrink
    val y = p.lat - a.lat
    val dx = (b.lon - a.lon) * shrink
    val dy = b.lat - a.lat
    val length = dx * dx + dy * dy
    val share = if (length == 0.0) 0.0 else ((x * dx + y * dy) / length).coerceIn(0.0, 1.0)
    return share to distanceMetres(p, Point(a.lat + share * dy, a.lon + share * dx / shrink))
}

/**
 * The route from where the car is, `ahead` metres of it, with no more points than a search needs: corners are kept,
 * straights are not.
 */
fun aheadLine(route: List<Point>, from: Point?, ahead: Double = SEARCH_AHEAD, points: Int = LINE_POINTS): List<Point> {
    if (route.size < 2) return route
    val start = if (from == null) 0 else route.indices.minBy { distanceMetres(route[it], from) }
    var gone = 0.0
    var end = start
    while (end < route.lastIndex && gone < ahead) {
        gone += distanceMetres(route[end], route[end + 1])
        end++
    }
    val piece = route.subList(start, end + 1)
    var tolerance = 25.0
    var thin = simplify(piece, tolerance)
    while (thin.size > points) {
        tolerance *= 2
        thin = simplify(piece, tolerance)
    }
    return thin
}

/** Ramer–Douglas–Peucker: drops points within `tolerance` metres of the line through their neighbours. */
private fun simplify(line: List<Point>, tolerance: Double): List<Point> {
    if (line.size < 3) return line
    val keep = BooleanArray(line.size)
    keep[0] = true
    keep[line.lastIndex] = true
    val open = ArrayDeque(listOf(0 to line.lastIndex))
    while (open.isNotEmpty()) {
        val (a, b) = open.removeLast()
        var far = -1
        var most = tolerance
        for (i in a + 1 until b) {
            val off = nearest(line[i], line[a], line[b]).second
            if (off > most) {
                far = i
                most = off
            }
        }
        if (far >= 0) {
            keep[far] = true
            open.addLast(a to far)
            open.addLast(far to b)
        }
    }
    return line.filterIndexed { i, _ -> keep[i] }
}

/** The stops with `place` put among them where the route passes it, so that a stop on the way is not driven back to. */
fun <T> insertStop(stops: List<T>, place: T, route: List<Point>, at: (T) -> Point): List<T> {
    val along = onLine(route, at(place)).along
    val index = stops.indexOfFirst { onLine(route, at(it)).along > along }
    return if (index < 0) stops + place else stops.take(index) + place + stops.drop(index)
}

/** A place on the route ahead, and how far before its end the route passes it. */
data class Station<T>(val place: T, val fromEnd: Double)

/**
 * Those of `places` a driver on `route` can pull into, in the order it passes them: close beside it, and where
 * `divided` says the road has a barrier down the middle, on the driver's own side (traffic keeps to the right).
 */
fun <T> stations(
    route: List<Point>, places: List<T>, divided: (Point) -> Boolean, within: Double = 200.0, at: (T) -> Point,
): List<Station<T>> {
    val length = route.zipWithNext().sumOf { (a, b) -> distanceMetres(a, b) }
    return places.map { it to onLine(route, at(it)) }
        .filter { (_, it) ->
            // Rest areas on a motorway stand further back than a station on a street.
            if (divided(it.spot)) it.right && it.off <= within * 1.5 else it.off <= within
        }
        .sortedBy { it.second.along }
        .map { Station(it.first, length - it.second.along) }
}
