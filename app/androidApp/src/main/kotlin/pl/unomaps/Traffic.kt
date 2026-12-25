package pl.unomaps

import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.LineCap
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import uniffi.unomaps_core.cellsAround

/** How one piece of road is going, in the direction its line runs: 0 free, 1 slow, 2 heavy, 3 standing. */
data class Congestion(val level: Int, val line: List<Point>, val speed: Int = 0)

/** Green, orange, red, dark red: fixed, so that the colours never change their meaning. */
internal val TrafficColours = listOf(Color(0xFF34A853), Color(0xFFF9AB00), Color(0xFFD93025), Color(0xFF7F1D1D))

fun parseTraffic(answer: String): List<Congestion> {
    val stretches = JSONArray(answer)
    return (0 until stretches.length()).map { i ->
        val stretch = stretches.getJSONObject(i)
        val line = stretch.getJSONArray("line")
        Congestion(
            stretch.getInt("level"),
            (0 until line.length()).map { line.getJSONArray(it).let { p -> Point(p.getDouble(0), p.getDouble(1)) } },
            stretch.optInt("speed"),
        )
    }
}

/**
 * The traffic around these places and in the `more` cells, those along a route or across the map on screen; asked anew
 * when they change and every half a minute. Only the cells are sent, each about 250 km².
 */
@Composable
fun rememberTraffic(
    community: Community, on: Boolean, more: () -> Collection<String> = { emptyList() }, places: () -> List<Point>,
): List<Congestion> {
    var traffic by remember { mutableStateOf(emptyList<Congestion>()) }
    val where by rememberUpdatedState(places)
    val besides by rememberUpdatedState(more)
    LaunchedEffect(on) {
        if (!on) traffic = emptyList()
        var asked = emptySet<String>()
        var since = 0
        while (on) {
            val cells = (where().flatMap { cellsAround(it.lat, it.lon) } + besides()).toSet()
            // Nowhere to look, as when the map is far out: what was drawn for somewhere else goes.
            if (cells.isEmpty()) {
                traffic = emptyList()
                asked = cells
            }
            if (cells.isNotEmpty() && (cells != asked || since >= 10)) {
                asked = cells
                since = 0
                try {
                    traffic = community.traffic(cells)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // No node: the map simply has no colours.
                    traffic = emptyList()
                }
            }
            since++
            delay(3_000)
        }
    }
    return traffic
}

/**
 * The slow parts of a route painted over its own line, as wide as it is: one road, one line. Call inside the map's
 * content, above the route.
 */
@Composable
fun RouteTraffic(id: String, line: List<Point>, parts: List<Part>, width: Dp) {
    for (level in 1..3) {
        val data = remember(line, parts) {
            val features = parts.filter { it.level == level }.map { stretchOf(line, it.from, it.to) }.filter { it.size > 1 }
                .map { cut ->
                    JSONObject().put("type", "Feature").put("properties", JSONObject()).put(
                        "geometry",
                        JSONObject().put("type", "LineString")
                            .put("coordinates", JSONArray(cut.map { JSONArray(listOf(it.lon, it.lat)) })),
                    )
                }
            GeoJsonData.JsonString(
                JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString(),
            )
        }
        val source = rememberGeoJsonSource(data)
        BelowRoadNames {
            LineLayer(
                id = "$id-slow-$level", source = source, color = const(TrafficColours[level]), width = const(width),
                cap = const(LineCap.Round), join = const(LineJoin.Round),
            )
        }
    }
}

/** Coloured lines along the roads, each to the right of its direction. Call inside the map's content. */
@Composable
fun TrafficLayers(traffic: List<Congestion>) {
    TrafficColours.forEachIndexed { level, colour ->
        val lines = traffic.filter { it.level == level }.map { stretch ->
            JSONObject().put("type", "Feature").put("properties", JSONObject()).put(
                "geometry",
                JSONObject().put("type", "LineString")
                    .put("coordinates", JSONArray(stretch.line.map { JSONArray(listOf(it.lon, it.lat)) })),
            )
        }
        val source = rememberGeoJsonSource(
            remember(traffic) {
                GeoJsonData.JsonString(JSONObject().put("type", "FeatureCollection").put("features", JSONArray(lines)).toString())
            },
        )
        BelowRoadNames {
            LineLayer(id = "traffic-$level", source = source, color = const(colour), width = const(4.dp), offset = const(3.dp))
        }
    }
}
