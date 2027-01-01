package pl.unomaps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import uniffi.ferrostar.TripState

/* The arrow on the route that shows the way through the next manoeuvre. */

/** How much of the road before and after the manoeuvre the arrow covers, in metres. */
private const val BEFORE = 35.0
private const val AFTER = 30.0

private fun between(a: Point, b: Point, part: Double) = Point(a.lat + (b.lat - a.lat) * part, a.lon + (b.lon - a.lon) * part)

/** The first `metres` of a line. */
private fun start(line: List<Point>, metres: Double): List<Point> {
    var left = metres
    val kept = line.take(1).toMutableList()
    for ((a, b) in line.zipWithNext()) {
        val long = distanceMetres(a, b)
        if (long >= left) {
            if (long > 0) kept += between(a, b, left / long)
            break
        }
        kept += b
        left -= long
    }
    return kept
}

/**
 * The line of the arrow: the end of the road `to` the manoeuvre, all of a roundabout that is gone round (`round`), and
 * the start of the road `from` it.
 */
fun turnLine(to: List<Point>, round: List<Point>, from: List<Point>): List<Point> =
    (start(to.asReversed(), BEFORE).asReversed() + round + start(from, AFTER))
        // Where one stretch ends the next begins.
        .fold(mutableListOf<Point>()) { line, point -> line.apply { if (lastOrNull() != point) add(point) } }

/** The line to mark on this trip, or nothing where there is no turn to show. */
private fun marked(trip: TripState.Navigating): List<Point> {
    val next = trip.visualInstruction?.primaryContent ?: return emptyList()
    val shown = junction(next)
    if (shown == Junction.Arrive || shown == Junction.Turn(0f)) return emptyList()
    fun step(i: Int) = trip.remainingSteps.getOrNull(i)?.geometry?.map { Point(it.lat, it.lng) }.orEmpty()
    // Before a roundabout the next step is its ring; on it, the current one is.
    return if (shown !is Junction.Roundabout) turnLine(step(0), emptyList(), step(1))
    else if (trip.remainingSteps.getOrNull(1)?.roundaboutExitNumber != null) turnLine(step(0), step(1), step(2))
    else turnLine(emptyList(), step(0), step(1))
}

private object ArrowHead : Painter() {
    override val intrinsicSize = Size.Unspecified

    override fun DrawScope.onDraw() {
        val head = Path().apply {
            moveTo(size.width * 0.5f, size.height * 0.12f)
            lineTo(size.width * 0.9f, size.height * 0.62f)
            lineTo(size.width * 0.1f, size.height * 0.62f)
            close()
        }
        drawPath(head, RouteEdge, style = Stroke(size.width * 0.18f, join = StrokeJoin.Round))
        drawPath(head, Color.White)
    }
}

/** Call inside the map's content, above the route. */
@Composable
fun TurnMarkLayers(trip: TripState.Navigating?) {
    // The car moving along a step changes nothing here: only another manoeuvre does.
    val line = remember(trip?.visualInstruction, trip?.remainingSteps?.size) { trip?.let(::marked).orEmpty() }
    val drawn = line.takeIf { it.size >= 2 }
    fun position(point: Point) = JSONArray(listOf(point.lon, point.lat))
    fun feature(type: String, coordinates: JSONArray) = JSONObject().put("type", "Feature").put("properties", JSONObject())
        .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates))
    fun data(features: List<JSONObject>) = GeoJsonData.JsonString(
        JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString(),
    )
    val body = rememberGeoJsonSource(
        remember(drawn) { data(listOfNotNull(drawn?.let { feature("LineString", JSONArray(it.map(::position))) })) },
    )
    val tip = rememberGeoJsonSource(
        remember(drawn) { data(listOfNotNull(drawn?.let { feature("Point", position(it.last())) })) },
    )
    val bearing = drawn?.let { heading(it[it.size - 2], it.last()) } ?: 0.0
    LineLayer(
        id = "turn-edge", source = body, minZoom = 14f, color = const(RouteEdge), width = const(10.dp),
        cap = const(LineCap.Round), join = const(LineJoin.Round),
    )
    LineLayer(
        id = "turn", source = body, minZoom = 14f, color = const(Color.White), width = const(6.dp),
        cap = const(LineCap.Round), join = const(LineJoin.Round),
    )
    SymbolLayer(
        id = "turn-head", source = tip, minZoom = 14f, iconImage = image(ArrowHead, DpSize(32.dp, 32.dp)),
        iconRotate = const(bearing.toFloat()), iconRotationAlignment = const(IconRotationAlignment.Map),
        iconAllowOverlap = const(true), iconIgnorePlacement = const(true),
    )
}
