package pl.unomaps

import uniffi.unomaps_core.Section

// What has been reported on a route: where along it, how much time the jams cost, and what closes it.

/** A report as this reads it; `end` is the far end of a jam reported along a stretch. */
data class Heard(
    val id: String, val kind: String, val at: Point, val bearing: Double?, val confirmed: Boolean, val end: Point? = null,
)

/** A report standing on a route, `along` metres from its start. */
data class Obstacle(val heard: Heard, val along: Double)

/** A piece of road others are driving slowly, in the direction its line runs. */
data class Slow(val line: List<Point>, val kmh: Int, val level: Int = 2)

/** A jam from `from` to `to` metres along a route, and the seconds it adds to what the router allowed for. */
data class Jam(val from: Double, val to: Double, val seconds: Double)

/** A slow part of a route, from `from` to `to` metres along it: 1 slow, 2 heavy, 3 standing. */
data class Part(val from: Double, val to: Double, val level: Int)

/** Section control on a route, driven from `from` to `to` metres along it: not always all of it. */
data class Measured(val section: Section, val from: Double, val to: Double)

data class Obstacles(
    val found: List<Obstacle> = emptyList(), val jams: List<Jam> = emptyList(),
    /** What to colour the route itself with. */
    val parts: List<Part> = emptyList(),
    /** Where the average speed is measured. */
    val measured: List<Measured> = emptyList(),
) {
    /** Seconds the jams add to the route from `done` metres on; a jam half driven costs half. */
    fun delay(done: Double = 0.0) = jams.sumOf {
        if (it.to <= done) 0.0 else it.seconds * ((it.to - maxOf(done, it.from)) / (it.to - it.from).coerceAtLeast(1.0))
    }
}

/** What a report is counted as: kinds a driver would not tell apart at a glance go together. */
fun obstacleGroup(kind: String) = when {
    kind == "road_closed" -> "road_closed"
    kind == "lane_blocked" -> "lane_blocked"
    kind == "jam" || kind == "standstill" -> "jam"
    kind.startsWith("crash") -> "crash"
    kind.startsWith("police") || kind == "inspection" -> "police"
    kind == "camera" || kind == "speed_camera" || kind == "red_light" -> "camera"
    else -> "hazard"
}

private const val ON_ROUTE = 40.0
/** Where a jam was reported at one spot only, it is taken to be this long. */
private const val SHORT_JAM = 400.0
private const val JAM_KMH = 15.0
private const val STANDSTILL_KMH = 4.0

/** Degrees between the way the route runs at `along` and the way the reporter was going. */
private fun against(line: List<Point>, along: Double, bearing: Double): Double {
    var gone = 0.0
    for ((a, b) in line.zipWithNext()) {
        gone += distanceMetres(a, b)
        if (gone >= along) return kotlin.math.abs((heading(a, b) - bearing + 540) % 360 - 180)
    }
    return 0.0
}

/** Seconds the router allows to get `metres` along, from each step's length and time. */
private fun allowed(steps: List<Pair<Double, Double>>, metres: Double): Double {
    var left = metres
    var seconds = 0.0
    for ((length, time) in steps) {
        if (left <= 0) break
        seconds += if (left >= length || length <= 0) time else time * left / length
        left -= length
    }
    return seconds
}

/** The part of `line` a slow piece of road covers, if it lies on it and runs its way. */
private fun covered(line: List<Point>, slow: Slow): Pair<Double, Double>? {
    if (slow.line.size < 2) return null
    val ends = listOf(slow.line.first(), slow.line[slow.line.size / 2], slow.line.last()).map { onLine(line, it) }
    if (ends.any { it.off > ON_ROUTE } || ends.last().along <= ends.first().along) return null
    return ends.first().along to ends.last().along
}

/** Metres between the places at which a section is held against a route, and how much of it makes it worth telling. */
private const val SAMPLE = 200.0
private const val WORTH_TELLING = 300.0

/** The sections `line` goes through in their own direction, wherever it joins or leaves them. */
fun measuredOn(line: List<Point>, sections: List<Section>): List<Measured> = sections.mapNotNull { section ->
    val shape = section.shape.map { Point(it.lat, it.lon) }
    if (line.size < 2 || shape.size < 2) return@mapNotNull null
    val length = shape.zipWithNext().sumOf { (a, b) -> distanceMetres(a, b) }
    val step = maxOf(SAMPLE, length / 60)
    val places = generateSequence(0.0) { it + step }.takeWhile { it < length }
        .mapNotNull { stretchOf(shape, it, length).firstOrNull() }.toList() + shape.last()
    // Its other carriageway runs beside the route too, but backwards.
    val on = places.map { onLine(line, it) }.zipWithNext().filter { (a, b) ->
        a.off <= ON_ROUTE && b.off <= ON_ROUTE && b.along > a.along && b.along - a.along < step * 2
    }
    if (on.isEmpty()) return@mapNotNull null
    Measured(section, on.first().first.along, on.last().second.along).takeIf { it.to - it.from >= WORTH_TELLING }
}.sortedBy { it.from }

/**
 * The reports on `line`, in the order it passes them, and what jams cost over the router's own `steps` (metres,
 * seconds): the confirmed ones reported, and the stretches `slow` drivers' speeds show. One phone's unconfirmed word is
 * shown but changes no arrival time. Speed cameras for the other direction are among them only with `camerasBoth`.
 */
fun obstacles(
    line: List<Point>, steps: List<Pair<Double, Double>>, heard: List<Heard>, slow: List<Slow> = emptyList(),
    camerasBoth: Boolean = false,
): Obstacles {
    if (line.size < 2) return Obstacles()
    val length = line.zipWithNext().sumOf { (a, b) -> distanceMetres(a, b) }
    val found = stations(line, heard, { false }, within = ON_ROUTE) { it.at }
        .map { Obstacle(it.place, length - it.fromEnd) }
        .filter {
            val off = it.heard.bearing?.let { way -> against(line, it.along, way) } ?: 0.0
            // One for a red light says nothing to those it does not watch.
            off <= 90 || camerasBoth && off > 120 && it.heard.kind in setOf("camera", "speed_camera")
        }
    // From, to, speed and how bad: what is reported and what drivers' speeds show, alike.
    val reported = found.filter { it.heard.confirmed && obstacleGroup(it.heard.kind) == "jam" }.map { jam ->
        val end = jam.heard.end?.let { onLine(line, it) }?.takeIf { it.off <= ON_ROUTE * 3 }?.along
        val from = if (end == null) jam.along - SHORT_JAM / 2 else minOf(jam.along, end)
        val to = if (end == null) jam.along + SHORT_JAM / 2 else maxOf(jam.along, end)
        val still = jam.heard.kind == "standstill"
        Crawl(from.coerceAtLeast(0.0), to.coerceAtMost(length), if (still) STANDSTILL_KMH else JAM_KMH, if (still) 3 else 2)
    }
    val driven = slow.mapNotNull { piece ->
        covered(line, piece)?.let { (from, to) -> Crawl(from, to, maxOf(piece.kmh.toDouble(), STANDSTILL_KMH), piece.level) }
    }
    // Cut where any of them begins or ends, so that a queue told twice over is counted once, at its slowest.
    val all = reported + driven
    val jams = mutableListOf<Jam>()
    val parts = mutableListOf<Part>()
    all.flatMap { listOf(it.from, it.to) }.distinct().sorted().zipWithNext { from, to ->
        val here = all.filter { it.from <= from && it.to >= to }.ifEmpty { return@zipWithNext }
        val level = here.maxOf { it.level }
        val before = parts.lastOrNull()
        if (before != null && before.level == level && from - before.to < SAME_QUEUE) parts[parts.lastIndex] = before.copy(to = to)
        else parts += Part(from, to, level)
        val extra = (to - from) / (here.minOf { it.kmh } / 3.6) - (allowed(steps, to) - allowed(steps, from))
        if (extra <= 0) return@zipWithNext
        val last = jams.lastOrNull()
        if (last != null && from - last.to < 1) jams[jams.lastIndex] = Jam(last.from, to, last.seconds + extra)
        else jams += Jam(from, to, extra)
    }
    return Obstacles(found, jams, parts)
}

/** Metres between two slow parts of one colour that are painted as one: a piece nobody sampled is not a clear road. */
private const val SAME_QUEUE = 600

private class Crawl(val from: Double, val to: Double, val kmh: Double, val level: Int)

/** The points of `line` from `from` to `to` metres along it, the two ends put exactly there. */
fun stretchOf(line: List<Point>, from: Double, to: Double): List<Point> {
    val cut = mutableListOf<Point>()
    var gone = 0.0
    for ((a, b) in line.zipWithNext()) {
        val length = distanceMetres(a, b)
        val next = gone + length
        fun at(metres: Double): Point {
            val share = if (length > 0) (metres - gone) / length else 0.0
            return Point(a.lat + share * (b.lat - a.lat), a.lon + share * (b.lon - a.lon))
        }
        if (next > from && gone < to) {
            if (cut.isEmpty()) cut += at(maxOf(from, gone))
            cut += at(minOf(to, next))
        }
        gone = next
    }
    return cut
}

/** A closure this near either end of a route cannot be gone around. */
private const val END_METRES = 300.0

/** Where `line` runs into a road others agree is closed, and could keep away from it. */
fun closures(line: List<Point>, heard: List<Heard>): List<Obstacle> {
    val length = line.zipWithNext().sumOf { (a, b) -> distanceMetres(a, b) }
    return obstacles(line, emptyList(), heard.filter { it.kind == "road_closed" && it.confirmed }).found
        .filter { it.along > END_METRES && length - it.along > END_METRES }
}

/**
 * The drive cut into pieces for a progress bar: metres of each, and whether it is jammed. Stops cut it too.
 */
fun pieces(total: Int, stops: List<Int>, jams: List<IntRange>): List<Pair<Int, Boolean>> {
    val cuts = (listOf(0, total) + stops + jams.flatMap { listOf(it.first, it.last) })
        .filter { it in 0..total }.distinct().sorted()
    return cuts.zipWithNext { a, b -> b - a to jams.any { a >= it.first && b <= it.last } }
}
