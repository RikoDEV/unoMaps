package pl.unomaps

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import android.util.Log
import uniffi.unomaps_core.Spot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource

/** What stands for the stop at `index` of a route with several, in the list and on the map: A, B, C. */
fun letter(index: Int) = ('A' + index).toString()

// The marks of a route. A list and the map beside it draw the same ones: these.

/** The blue dot the phone is, where a route sets off from. */
object HerePainter : Painter() {
    override val intrinsicSize = Size.Unspecified

    override fun DrawScope.onDraw() {
        val radius = size.minDimension / 2
        // A faint ring outside the white keeps it apart from a pale map, as on the pins.
        drawCircle(Color(0x33000000), radius)
        drawCircle(Color.White, radius * 0.94f)
        drawCircle(Color(0xFF1A73E8), radius * 0.64f)
    }
}

/** "Your location" in a list. */
@Composable
fun HereMark(size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) { with(HerePainter) { draw(this@Canvas.size) } }
}

/** A stop in a list: the place's own pin where it is the only one to go to, its letter where there are several. */
@Composable
fun EndMark(places: List<Place>, index: Int, size: Dp = 22.dp) {
    if (places.size == 1) return PlaceBadge(lookOf(places[index].kind), size)
    Box(
        Modifier.size(size).background(Color.White, CircleShape).border(2.dp, LetterInk, CircleShape),
        Alignment.Center,
    ) { Text(letter(index), color = LetterInk, style = MaterialTheme.typography.labelMedium) }
}

/** The same on a map. Inside its content, above the route. */
@Composable
fun EndMarks(places: List<Place>, dark: Boolean, small: Boolean = false) {
    if (places.size > 1) WaypointMarks(places, small)
    else PlaceLayers("destination", places, dark, size = if (small) 24.dp else 30.dp, named = false)
}

private val LetterInk = Color(0xFF202124)

/** A lettered ring on each place of a route with several, as the list of them names them. Inside a map's content. */
@Composable
private fun WaypointMarks(places: List<Place>, small: Boolean) {
    val source = rememberGeoJsonSource(
        remember(places) {
            GeoJsonData.JsonString(
                JSONObject().put("type", "FeatureCollection").put(
                    "features",
                    JSONArray(
                        places.mapIndexed { i, place ->
                            JSONObject().put("type", "Feature").put("properties", JSONObject().put("letter", letter(i)))
                                .put(
                                    "geometry",
                                    JSONObject().put("type", "Point")
                                        .put("coordinates", JSONArray(listOf(place.point.lon, place.point.lat))),
                                )
                        },
                    ),
                ).toString(),
            )
        },
    )
    CircleLayer(
        id = "waypoints", source = source, color = const(Color.White), radius = const(if (small) 8.dp else 11.dp),
        strokeColor = const(LetterInk), strokeWidth = const(2.dp),
    )
    SymbolLayer(
        id = "waypoint-letters", source = source, textField = format(span(feature["letter"].asString())),
        textFont = const(listOf("Noto Sans Regular")), textSize = const(if (small) 10.sp else 13.sp),
        textColor = const(LetterInk), textAllowOverlap = const(true), textIgnorePlacement = const(true),
    )
}

/** The rest areas a driver can pull into along a route being looked at. */
@Composable
fun rememberAlongRoute(line: List<Point>, truck: Boolean, unnamed: String): List<Sight> {
    val found by produceState(emptyList<Sight>(), line, truck) {
        value = emptyList()
        if (line.size < 2) return@produceState
        value = try {
            val seen = PlaceApi.roadAhead(aheadLine(line, null), truck) { unnamed }
            withContext(Dispatchers.Default) {
                onRoute(line, seen) { false }.map { it.place }.filter { it.kind == AheadKind.Rest }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "nothing known along the route", failed)
            emptyList()
        }
    }
    return found
}
