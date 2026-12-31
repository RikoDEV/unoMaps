package pl.unomaps

import java.time.Instant

/** Between two points of a path further apart than this, and than its own usual step, nothing is known of the way. */
private const val GAP_METRES = 500.0

/** What lies further than this from the drive is a fault of the position, not a part of it. */
private const val STRAY_METRES = 5_000.0

/** A recorded path, cut where the position jumped: the two sides of a jump were not driven between. */
fun pieces(path: List<Point>): List<List<Point>> {
    if (path.size < 2) return listOf(path)
    val steps = path.zipWithNext { a, b -> distanceMetres(a, b) }
    // A long drive is kept at longer steps.
    val gap = maxOf(GAP_METRES, 5 * steps.sorted()[steps.size / 2])
    val out = mutableListOf(mutableListOf(path.first()))
    for (i in steps.indices) {
        if (steps[i] > gap) out.add(mutableListOf())
        out.last().add(path[i + 1])
    }
    return out
}

/** The pieces worth drawing: the longest drive and what is near it, so that one bad fix does not frame a whole country. */
fun drawn(path: List<Point>): List<List<Point>> {
    val all = pieces(path).filter { it.size > 1 }
    val main = all.maxByOrNull { piece -> piece.zipWithNext { a, b -> distanceMetres(a, b) }.sum() } ?: return emptyList()
    return all.filter { piece -> piece === main || main.any { distanceMetres(it, piece.first()) < STRAY_METRES } }
}

private fun String.xml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** A name for a trip in a file, from the roads it began and ended on. */
private fun Trip.label() = listOfNotNull(from, to).distinct().joinToString(" - ").ifEmpty { Instant.ofEpochMilli(start).toString() }

/** The paths of trips as GPX tracks, which map programs read. A jump starts a new segment. */
fun gpx(trips: List<Trip>): String = buildString {
    appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
    appendLine("""<gpx version="1.1" creator="unoMaps" xmlns="http://www.topografix.com/GPX/1/1">""")
    for (trip in trips.filter { it.path.size >= 2 }) {
        appendLine("<trk><name>${trip.label().xml()}</name><desc>${Instant.ofEpochMilli(trip.start)}</desc>")
        for (piece in pieces(trip.path)) {
            appendLine("<trkseg>")
            piece.forEach { appendLine("""<trkpt lat="${it.lat}" lon="${it.lon}"/>""") }
            appendLine("</trkseg>")
        }
        appendLine("</trk>")
    }
    appendLine("</gpx>")
}

/** A cell of text. One that a spreadsheet would take for a formula is kept from being one. */
private fun cell(text: String?): String {
    val safe = text.orEmpty().let { if (it.firstOrNull() in listOf('=', '+', '-', '@')) "'$it" else it }
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

/** One line for a trip, for a spreadsheet. Times are UTC. */
fun csv(trips: List<Trip>): String = buildString {
    appendLine("start,end,from,to,distance_m,duration_s,top_kmh,score,harsh_braking,harsh_acceleration,harsh_cornering")
    for (t in trips) {
        appendLine(
            listOf(
                Instant.ofEpochMilli(t.start), Instant.ofEpochMilli(t.end), cell(t.from), cell(t.to), t.metres.toLong(),
                t.seconds.toLong(), t.topKmh.toLong(), t.score, t.brakes, t.accelerations, t.corners,
            ).joinToString(","),
        )
    }
}
