package pl.unomaps

import androidx.compose.ui.unit.DpSize
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.layers.SymbolLayer
import uniffi.unomaps_core.categoryOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Card
import androidx.compose.material3.ListItemShapes
import androidx.compose.runtime.remember
import androidx.compose.ui.input.pointer.pointerInput
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal const val MONTH_MS = 30 * 86_400_000L

private fun scoreColour(score: Int) = when {
    score >= 80 -> Color(0xFF2E7D32)
    score >= 60 -> Color(0xFFEF6C00)
    else -> Color(0xFFC62828)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScoreBadge(score: Int, size: Dp) {
    Box(Modifier.size(size).background(scoreColour(score), MaterialShapes.Cookie12Sided.toShape()), Alignment.Center) {
        Text(
            "$score", color = Color.White,
            style = if (size > 64.dp) MaterialTheme.typography.displaySmallEmphasized
            else MaterialTheme.typography.titleMediumEmphasized,
        )
    }
}

@Composable
private fun date(at: Long) = DateUtils.formatDateTime(
    LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
)

@Composable
private fun name(trip: Trip) = when {
    trip.from != null && trip.to != null && trip.from != trip.to -> "${trip.from} → ${trip.to}"
    else -> trip.from ?: stringResource(R.string.trip)
}

/** The driver's trips and how they were driven, over the map. */
@Composable
fun TripsScreen(log: TripLog, style: String, onClose: () -> Unit) {
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { log.load() }
    val trip = log.trips.firstOrNull { it.start == opened }
    val back = { if (opened != null) opened = null else onClose() }
    BackHandler(onBack = back)
    PageScaffold(stringResource(if (trip != null) R.string.trip else R.string.trips), back, key = trip?.start) {
        if (trip != null) {
            TripPage(trip, style, log.events.filter { trip.covers(it.at) }) { log.delete(trip); opened = null }
        } else {
            TripList(log) { opened = it.start }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TripList(log: TripLog, onOpen: (Trip) -> Unit) {
    var clearing by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    val trips = log.trips
    val month = trips.filter { it.start >= System.currentTimeMillis() - MONTH_MS }
    overallScore(month)?.let { score ->
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 8.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
        ) {
            ScoreBadge(score, 128.dp)
            Text(stringResource(R.string.trips_score), style = MaterialTheme.typography.titleMediumEmphasized)
            Text(
                pluralStringResource(R.plurals.trips_month, month.size, month.size) + " · " +
                    formatDistance(month.sumOf { it.metres }) + " · " + formatDuration(month.sumOf { it.seconds }),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
    if (trips.isEmpty()) {
        Text(
            stringResource(R.string.trips_none), Modifier.padding(24.dp),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
        )
    } else {
        Group(R.string.trips_recent) {
            trips.forEach { trip ->
                row { shapes ->
                    ActionRow(
                        shapes, name(trip), { onOpen(trip) },
                        date(trip.start) + " · " + formatDistance(trip.metres) + " · " + formatDuration(trip.seconds),
                        leading = { ScoreBadge(trip.score, 40.dp) },
                    )
                }
            }
        }
    }
    Group(R.string.trips_data) {
        row { SwitchRow(it, R.string.trips_record, log.recording, R.drawable.ic_trips, R.string.trips_record_note, log::record) }
        if (trips.isNotEmpty()) {
            row { ActionRow(it, stringResource(R.string.export_trips), { exporting = true }, leading = { RowIcon(R.drawable.ic_s_download) }) }
            row { ActionRow(it, stringResource(R.string.trips_clear), { clearing = true }, leading = { RowIcon(R.drawable.ic_close) }) }
        }
    }
    if (exporting) TripExportSheet(trips, one = false) { exporting = false }
    if (clearing) {
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            onDismissRequest = { clearing = false },
            title = { Text(stringResource(R.string.trips_clear)) },
            text = { Text(stringResource(R.string.trips_clear_note)) },
            confirmButton = {
                Button(
                    { log.clear(); clearing = false }, shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton({ clearing = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** One thing the score looks at: what it took off, and how much of its share is left. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Rows.Part(label: Int, events: String, points: Int, cap: Int) {
    val lost = if (points == 0) "0" else "−$points"
    val name = stringResource(label)
    row { shapes ->
        SegmentedListItem(
            shapes = shapes, colors = rowColours(),
            trailingContent = { Text(lost, style = MaterialTheme.typography.titleMediumEmphasized) },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(events)
                    LinearWavyProgressIndicator(
                        progress = { 1f - points.toFloat() / cap }, modifier = Modifier.fillMaxWidth(),
                        color = scoreColour(100 - points * 100 / cap),
                    )
                }
            },
        ) { Text(name) }
    }
}

@Composable
private fun TripPage(trip: Trip, style: String, events: List<TripEvents.Event>, onDelete: () -> Unit) {
    var exporting by rememberSaveable { mutableStateOf(false) }
    if (exporting) TripExportSheet(listOf(trip), one = true) { exporting = false }
    ScoreBadge(trip.score, 128.dp)
    Text(name(trip), style = MaterialTheme.typography.titleMediumEmphasized, textAlign = TextAlign.Center)
    Text(
        date(trip.start), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // Cut where the position jumped, so that no line is drawn over ground that was not driven.
    val lines = remember(trip) { drawn(trip.path) }
    if (lines.isNotEmpty()) RouteCard(lines.flatten(), style, lines = lines)
    val known = (100 * trip.knownMetres / trip.metres).roundToInt().coerceIn(0, 100)
    val speeding = stringResource(R.string.trip_limit_known, known)
    val braking = pluralStringResource(R.plurals.trip_times, trip.brakes, trip.brakes)
    val accelerating = pluralStringResource(R.plurals.trip_times, trip.accelerations, trip.accelerations)
    val cornering = pluralStringResource(R.plurals.trip_times, trip.corners, trip.corners)
    // The caps are the core's.
    Parts(
        listOf(
            { Part(R.string.trip_speeding, speeding, trip.speedingPoints, 60) },
            { Part(R.string.trip_braking, braking, trip.brakingPoints, 25) },
            { Part(R.string.trip_accelerating, accelerating, trip.accelerationPoints, 15) },
            { Part(R.string.trip_cornering, cornering, trip.corneringPoints, 15) },
        ),
    )
    Reports(events)
    val distance = formatDistance(trip.metres)
    val duration = formatDuration(trip.seconds)
    val average = "${(trip.metres / trip.seconds.coerceAtLeast(1.0) * 3.6).roundToInt()} km/h"
    val top = "${trip.topKmh.roundToInt()} km/h"
    val labels = listOf(
        Triple(stringResource(R.string.trip_distance), distance, R.drawable.ic_s_ruler),
        Triple(stringResource(R.string.trip_duration), duration, R.drawable.ic_s_clock),
        Triple(stringResource(R.string.trip_average), average, R.drawable.ic_speed),
        Triple(stringResource(R.string.trip_top), top, R.drawable.ic_s_top),
    )
    Group(R.string.trip_numbers) {
        labels.forEach { (label, value, icon) -> row { InfoRow(it, label, value, icon) } }
        row { ActionRow(it, stringResource(R.string.export_trip), { exporting = true }, leading = { RowIcon(R.drawable.ic_s_download) }) }
        row { ActionRow(it, stringResource(R.string.trip_delete), onDelete, leading = { RowIcon(R.drawable.ic_close) }) }
    }
}

/** Where the trip went: a small map that shows it all and does not move under a finger. */
@Composable
fun RouteCard(
    path: List<Point>, style: String, modifier: Modifier = Modifier, height: Dp = 240.dp,
    stops: List<Place> = emptyList(), dark: Boolean = false,
    /** Where a way yet to be driven ends. A drive that was made ends at a spot with no name. */
    to: Place? = null,
    /** The slow parts of a way yet to be driven. */
    slow: List<Part> = emptyList(),
    /** What is drawn, where the path is not one unbroken line. */
    lines: List<List<Point>> = listOf(path),
) {
    val line = remember(lines) {
        geoJson("MultiLineString", JSONArray(lines.map { piece -> JSONArray(piece.map { it.pair() }) }))
    }
    val start = remember(path) { geoJson("Point", path.first().pair()) }
    val end = remember(path) { geoJson("Point", path.last().pair()) }
    val box = remember(path) {
        // A little room at least, so that a straight street is not framed to nothing.
        val margin = 0.001
        BoundingBox(
            southwest = Position(path.minOf { it.lon } - margin, path.minOf { it.lat } - margin),
            northeast = Position(path.maxOf { it.lon } + margin, path.maxOf { it.lat } + margin),
        )
    }
    val map = rememberMapState(
        baseStyle = BaseStyle.Json(style),
        initialCameraPosition = CameraPosition(
            center = Position((box.southwest.longitude + box.northeast.longitude) / 2, path.first().lat), zoom = 12.0,
        ),
    ) {
        val route = rememberGeoJsonSource(GeoJsonData.JsonString(line))
        BelowRoadNames {
            LineLayer(id = "trip-edge", source = route, color = const(RouteEdge), width = const(8.dp))
            LineLayer(id = "trip", source = route, color = const(RouteColour), width = const(5.dp))
        }
        RouteTraffic("trip", path, slow, 5.dp)
        SymbolLayer(
            id = "trip-here", source = rememberGeoJsonSource(GeoJsonData.JsonString(start)),
            iconImage = image(HerePainter, DpSize(20.dp, 20.dp)), iconAllowOverlap = const(true),
        )
        EndMarks(stops + (to ?: Place("", "", path.last())), dark)
    }
    LaunchedEffect(map, box) {
        map.animateCameraToBounds(box, CameraFit(fitPadding = DpPadding(left = 24.dp, top = 24.dp, right = 24.dp, bottom = 40.dp)))
    }
    Card(
        modifier.widthIn(max = 640.dp).fillMaxWidth().height(height).padding(top = 8.dp),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Box(Modifier.fillMaxSize()) {
            MaplibreMap(modifier = Modifier.fillMaxSize(), state = map, overlay = {})
            // Takes the touches, so that the page scrolls and not the map.
            Box(Modifier.fillMaxSize().pointerInput(Unit) {})
            Credits(corner = true, folded = true)
        }
    }
}

private fun Point.pair() = JSONArray(listOf(lon, lat))

private fun geoJson(type: String, coordinates: JSONArray) = JSONObject().put("type", "Feature")
    .put("properties", JSONObject())
    .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates)).toString()

/** What the driver reported on the way, kind by kind, and how many drivers that helped. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Reports(events: List<TripEvents.Event>) {
    val reports = events.filter { it.what != THANKED && it.what != HELPED }.groupBy { it.what }
        .mapValues { (_, all) -> all.sumOf { it.count } }.entries.sortedByDescending { it.value }
    val thanked = events.filter { it.what == THANKED }.sumOf { it.count }
    val helped = events.filter { it.what == HELPED }.sumOf { it.count }
    Group(R.string.trip_reports) {
        if (reports.isEmpty()) {
            row { InfoRow(it, stringResource(R.string.trip_no_reports), stringResource(R.string.trip_no_reports_note), R.drawable.ic_report) }
        }
        reports.forEach { (kind, count) ->
            row { shapes ->
                CountRow(shapes, stringResource(kindLabel(kind)), count) {
                    Badge(categoryOf(kind), kindGlyph(kind), 40.dp)
                }
            }
        }
        if (thanked > 0) {
            row { shapes ->
                CountRow(shapes, stringResource(R.string.trip_thanked), thanked) {
                    ShapeIcon(MaterialShapes.Cookie9Sided, Color(0xFF2E7D32), R.drawable.ic_thumb_up)
                }
            }
        }
        if (helped > 0) {
            row { shapes ->
                CountRow(shapes, stringResource(R.string.trip_helped), helped) {
                    ShapeIcon(MaterialShapes.Cookie9Sided, Color(0xFF00695C), R.drawable.ic_thumb_up)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CountRow(shapes: ListItemShapes, label: String, count: Int, leading: @Composable () -> Unit) {
    SegmentedListItem(
        shapes = shapes, colors = rowColours(), leadingContent = leading, verticalAlignment = Alignment.CenterVertically,
        trailingContent = { Text("$count", style = MaterialTheme.typography.titleMediumEmphasized) },
    ) { Text(label) }
}

@Composable
private fun Parts(parts: List<@Composable Rows.() -> Unit>) {
    val built = Rows()
    parts.forEach { built.it() }
    Group(R.string.trip_score_parts) { built.all.forEach(::row) }
}
