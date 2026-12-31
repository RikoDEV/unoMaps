package pl.unomaps

import kotlin.math.max
import kotlin.math.min

/* Which boxes are worth downloading: ready-made ones, those along a route and those where the driver goes. */

/** The voivodeships, by the boxes around them. */
val VOIVODESHIPS: List<Pair<String, Box>> = listOf(
    "Dolnośląskie" to Box(50.09, 14.82, 51.81, 17.80),
    "Kujawsko-pomorskie" to Box(52.33, 17.24, 53.79, 19.76),
    "Lubelskie" to Box(50.25, 21.61, 52.29, 24.15),
    "Lubuskie" to Box(51.36, 14.53, 53.13, 16.43),
    "Łódzkie" to Box(50.84, 18.07, 52.40, 20.66),
    "Małopolskie" to Box(49.17, 19.08, 50.53, 21.42),
    "Mazowieckie" to Box(51.01, 19.25, 53.49, 23.13),
    "Opolskie" to Box(49.97, 16.91, 51.20, 18.72),
    "Podkarpackie" to Box(49.00, 21.13, 50.83, 23.55),
    "Podlaskie" to Box(52.27, 21.58, 54.42, 23.95),
    "Pomorskie" to Box(53.48, 16.69, 54.84, 19.66),
    "Śląskie" to Box(49.38, 18.03, 51.10, 19.98),
    "Świętokrzyskie" to Box(50.17, 19.70, 51.35, 21.87),
    "Warmińsko-mazurskie" to Box(53.13, 19.13, 54.46, 22.82),
    "Wielkopolskie" to Box(51.09, 15.77, 53.66, 19.11),
    "Zachodniopomorskie" to Box(52.63, 14.12, 54.58, 16.99),
)

operator fun Box.contains(point: Point) = point.lat in south..north && point.lon in west..east

/** A box with about `km` of room on every side of a point. */
fun boxAround(point: Point, km: Double = 15.0): Box {
    val lat = km / 111.0
    val lon = km / 68.0
    return Box(point.lat - lat, point.lon - lon, point.lat + lat, point.lon + lon)
}

private fun Box.with(p: Point) = Box(min(south, p.lat), min(west, p.lon), max(north, p.lat), max(east, p.lon))

/** Room beside the road, for a detour: about three kilometres. */
private fun Box.widened() = Box(south - 0.03, west - 0.045, north + 0.03, east + 0.045)

/** How many map tiles one piece of a route's corridor may take: several small boxes waste less than one big one. */
private const val PIECE_TILES = 4_000L

/** Boxes that together cover the road along a line. */
fun corridor(line: List<Point>): List<Box> {
    if (line.isEmpty()) return emptyList()
    val pieces = ArrayList<Box>()
    var last = line.first()
    var box = Box(last.lat, last.lon, last.lat, last.lon)
    for (point in line) {
        // A straight stretch may have its points far apart.
        val steps = (max(kotlin.math.abs(point.lat - last.lat), kotlin.math.abs(point.lon - last.lon)) / 0.05).toInt() + 1
        val from = last
        for (i in 1..steps) {
            val at = Point(from.lat + (point.lat - from.lat) * i / steps, from.lon + (point.lon - from.lon) * i / steps)
            val grown = box.with(at)
            box = if (tileCount(grown.widened()) > PIECE_TILES) {
                pieces.add(box.widened())
                // Begun where the one before ends, so that there is no gap between them.
                Box(last.lat, last.lon, last.lat, last.lon).with(at)
            } else {
                grown
            }
            last = at
        }
    }
    pieces.add(box.widened())
    return pieces
}

/** Drives that ended this often near one spot make it a place the driver goes. */
private const val OFTEN = 3

/** Where drives keep ending, the most frequent first. */
fun frequentEnds(ends: List<Point>): List<Point> {
    val groups = ArrayList<MutableList<Point>>()
    for (end in ends) {
        groups.firstOrNull { distanceMetres(it.first(), end) < 5_000 }?.add(end) ?: groups.add(mutableListOf(end))
    }
    return groups.filter { it.size >= OFTEN }.sortedByDescending { it.size }.map { it.first() }
}
