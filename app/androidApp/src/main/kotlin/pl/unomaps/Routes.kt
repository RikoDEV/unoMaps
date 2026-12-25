package pl.unomaps

/**
 * Where to put a route's time label: the sampled point of `route` farthest from every other route, so that each label
 * sits where its route can be told apart. With nothing to compare against, the middle.
 */
fun labelPoint(route: List<Point>, others: List<List<Point>>): Point? {
    if (route.isEmpty()) return null
    if (others.all { it.isEmpty() }) return route[route.size / 2]
    fun thin(line: List<Point>, to: Int) = line.filterIndexed { i, _ -> i % maxOf(1, line.size / to) == 0 }
    val rest = others.flatMap { thin(it, 300) }
    return thin(route, 60).maxByOrNull { point -> rest.minOf { distanceMetres(point, it) } }
}

/** The name of the road that carries most of a route, given each step's road name and length. */
fun mainRoad(steps: List<Pair<String?, Double>>): String? = steps
    .filter { !it.first.isNullOrBlank() }
    .groupBy({ it.first!! }, { it.second })
    .maxByOrNull { it.value.sum() }
    ?.key

/** Whether `route` stays on the road of `current`, apart from the odd point: sampled points within 40 m of it. */
fun sameWay(route: List<Point>, current: List<Point>): Boolean {
    if (route.isEmpty() || current.size < 2) return false
    val sampled = route.filterIndexed { i, _ -> i % maxOf(1, route.size / 40) == 0 }
    return sampled.count { point -> current.zipWithNext().any { (a, b) -> offLine(point, a, b) < 40 } } >= sampled.size * 0.95
}

/** Metres from `p` to the stretch between `a` and `b`, treating the ground as flat over that distance. */
private fun offLine(p: Point, a: Point, b: Point): Double {
    val shrink = kotlin.math.cos(Math.toRadians(a.lat))
    val x = (p.lon - a.lon) * shrink
    val y = p.lat - a.lat
    val dx = (b.lon - a.lon) * shrink
    val dy = b.lat - a.lat
    val length = dx * dx + dy * dy
    val along = if (length == 0.0) 0.0 else ((x * dx + y * dy) / length).coerceIn(0.0, 1.0)
    return distanceMetres(p, Point(a.lat + along * dy, a.lon + along * dx / shrink))
}
