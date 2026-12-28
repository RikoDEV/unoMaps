package pl.unomaps

import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.case
import androidx.compose.runtime.key
import uniffi.unomaps_core.CarBrand
import uniffi.unomaps_core.Spot
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import org.maplibre.compose.layers.FillLayer
import kotlin.math.sin
import kotlin.math.cos
import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.Case
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.ImageValue
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonOptions
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Kind
import uniffi.unomaps_core.categoryOf

fun categoryIcon(category: Category): Int = when (category) {
    Category.POLICE -> R.drawable.ic_police
    Category.CAMERA -> R.drawable.ic_camera
    Category.CRASH -> R.drawable.ic_crash
    Category.HAZARD -> R.drawable.ic_hazard
    Category.WORKS -> R.drawable.ic_works
    Category.JAM -> R.drawable.ic_jam
    Category.DRONE -> R.drawable.ic_drone
    Category.TRUCK -> R.drawable.ic_truck_limit
}

private fun features(geometries: List<Pair<String, JSONArray>>) = GeoJsonData.JsonString(
    JSONObject().put("type", "FeatureCollection").put(
        "features",
        JSONArray(
            geometries.map { (type, coordinates) ->
                JSONObject().put("type", "Feature").put("properties", JSONObject())
                    .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates))
            },
        ),
    ).toString(),
)

private fun Point.pair() = JSONArray(listOf(lon, lat))

/** A circle of `metres` around a point, as the corners of a polygon. */
private fun ring(centre: Point, metres: Double): JSONArray {
    val north = metres / 111_195
    val east = north / cos(Math.toRadians(centre.lat))
    return JSONArray(
        (0..36).map {
            val turn = Math.toRadians(it * 10.0)
            JSONArray(listOf(centre.lon + east * sin(turn), centre.lat + north * cos(turn)))
        },
    )
}

/** Where the average speed is measured. */
internal val SectionColour = Color(0xFFC62828)

/** Closer in than this each thing has its own icon; farther out, things close together are counted as one. */
private const val SINGLES_ZOOM = 12f

/**
 * Reports, cameras, jams and average-speed sections. Where a map is there to compare routes, `only` names the points
 * worth showing, each drawn by itself however far out; the rest would bury the route. Call inside the map's content.
 */
@Composable
fun ReportLayers(area: Area, only: List<Heard>? = null) {
    val sections = rememberGeoJsonSource(
        remember(area.sections) {
            features(area.sections.map { "LineString" to JSONArray(it.shape.map { p -> JSONArray(listOf(p.lon, p.lat)) }) })
        },
    )
    BelowRoadNames { LineLayer(id = "sections", source = sections, color = const(SectionColour.copy(alpha = 0.7f)), width = const(3.dp)) }
    val jams = rememberGeoJsonSource(
        remember(area.jams) { features(area.jams.map { (from, to) -> "LineString" to JSONArray(listOf(from.pair(), to.pair())) }) },
    )
    // Cased in white: roads are orange and red themselves.
    BelowRoadNames {
        LineLayer(id = "jams-casing", source = jams, color = const(Color.White), width = const(11.dp))
        LineLayer(id = "jams", source = jams, color = const(Color(0xFFB71C1C)), width = const(7.dp))
    }

    // A declared flight is an area, never a drone at a point.
    val (declared, pointed) = remember(area.spots) { area.spots.partition { it.kind == "drone_declared" } }
    val flights = rememberGeoJsonSource(
        remember(declared) { features(declared.map { "Polygon" to JSONArray(listOf(ring(it.point, it.size ?: 0.0))) }) },
    )
    BelowRoadNames {
        FillLayer(id = "flights", source = flights, color = const(Color(0x2600695C)))
        LineLayer(id = "flights-edge", source = flights, color = const(Color(0xFF00695C)), width = const(2.dp))
    }

    // One layer for all of them: a layer to each kind is felt as every screen opens.
    val shown = only ?: remember(pointed) { pointed.map { Heard(it.id, it.kind, it.point, it.bearing, it.confirmed) } }
    val spots = remember(shown) { spotPoints(shown) }
    val present = remember(shown) { shown.map { categoryOf(it.kind) }.distinct() }
    val icons = present.map { key(it) { case(it.name, image(painterResource(categoryIcon(it)))) } }

    val all = rememberGeoJsonSource(
        if (only == null) spots else remember { spotPoints(emptyList()) },
        remember { GeoJsonOptions { cluster = true; clusterRadius = 40; clusterMaxZoom = SINGLES_ZOOM.toInt() - 1 } },
    )
    CircleLayer(
        id = "clusters", source = all, maxZoom = SINGLES_ZOOM, filter = feature.has("point_count"),
        color = const(Color(0xFFEF6C00)),
        radius = const(13.dp), strokeColor = const(Color.White), strokeWidth = const(2.dp),
    )
    SymbolLayer(
        id = "cluster-counts", source = all, maxZoom = SINGLES_ZOOM, filter = feature.has("point_count"),
        textField = format(span(feature["point_count_abbreviated"].asString())),
        textFont = const(listOf("Noto Sans Regular")), textColor = const(Color.White), textAllowOverlap = const(true),
    )
    // With nothing near it to be counted with, a thing keeps its own icon. What is counted has no category.
    SpotLayer("lone-spots", all, icons, maxZoom = SINGLES_ZOOM, filter = feature.has("category"))
    SpotLayer("spots", rememberGeoJsonSource(spots), icons, minZoom = if (only == null) SINGLES_ZOOM else 0f)
}

private fun spotPoints(shown: List<Heard>) = GeoJsonData.JsonString(
    JSONObject().put("type", "FeatureCollection").put(
        "features",
        JSONArray(
            shown.map {
                JSONObject().put("type", "Feature")
                    .put(
                        "properties",
                        JSONObject().put("category", categoryOf(it.kind).name)
                            .put("confirmed", if (it.confirmed) "yes" else "no"),
                    )
                    .put("geometry", JSONObject().put("type", "Point").put("coordinates", it.at.pair()))
            },
        ),
    ).toString(),
)

/** Things on the road, each with the icon of its category. */
@Composable
private fun SpotLayer(
    id: String,
    source: VectorSource,
    icons: List<Case<StringValue, ImageValue>>,
    minZoom: Float = 0f,
    maxZoom: Float = 24f,
    // True of everything drawn here. A bare "true" is no filter to the map, which then leaves the whole layer out.
    filter: Expression<BooleanValue> = feature.has("category"),
) {
    SymbolLayer(
        id = id, source = source, minZoom = minZoom, maxZoom = maxZoom, filter = filter,
        iconImage = if (icons.isEmpty()) const("").cast()
        else switch(feature["category"].asString(), *icons.toTypedArray(), fallback = const("").cast()),
        iconAllowOverlap = const(true),
        // What nobody has confirmed is drawn faded.
        iconOpacity = switch(feature["confirmed"].asString(), case("no", const(0.5f)), fallback = const(1f)),
    )
}

/**
 * What a tile on the first screen stands for. A driver reads six of them at a glance; the variants come only after, and
 * where one of them is the usual case it is sent by itself if nothing more is tapped.
 */
enum class ReportGroup(
    val label: Int, val category: Category, val glyph: Int, val usual: Kind?, vararg val kinds: Kind,
) {
    Police(
        R.string.category_police, Category.POLICE, R.drawable.ic_g_police, Kind.POLICE,
        Kind.POLICE, Kind.POLICE_UNMARKED,
    ),
    Camera(R.string.kind_camera, Category.CAMERA, R.drawable.ic_g_speed_camera, Kind.SPEED_CAMERA, Kind.SPEED_CAMERA),
    Crash(
        R.string.category_crashes, Category.CRASH, R.drawable.ic_g_crash, Kind.CRASH,
        Kind.CRASH, Kind.CRASH_MAJOR, Kind.CRASH_PILE_UP,
    ),
    Hazard(
        R.string.category_hazards, Category.HAZARD, R.drawable.ic_g_hazard, null,
        Kind.STOPPED_CAR, Kind.OBJECT, Kind.ANIMAL, Kind.POTHOLE, Kind.ICE, Kind.FOG, Kind.FLOOD,
    ),
    Traffic(R.string.category_jams, Category.JAM, R.drawable.ic_g_jam, Kind.JAM, Kind.JAM, Kind.STANDSTILL),
    Closure(R.string.report_closure, Category.WORKS, R.drawable.ic_g_lane_blocked, null, Kind.LANE_BLOCKED, Kind.ROAD_CLOSED),

    /** Seldom wanted, so behind a small button of their own. */
    Truck(
        R.string.vehicle_truck, Category.TRUCK, R.drawable.ic_g_low_bridge, null,
        Kind.LOW_BRIDGE, Kind.WEIGHT_LIMIT, Kind.NO_TRUCKS, Kind.PARKING_FULL, Kind.INSPECTION,
    ),
    Other(R.string.report_more, Category.DRONE, R.drawable.ic_g_drone, null, Kind.DRONE, Kind.WRONG_LIMIT, Kind.MISSING_ROAD),
}

/** How long the variants wait before the usual one is sent. */
private const val USUAL_MS = 10_000
/** Longer: a name has to be found among a dozen. */
private const val BRAND_MS = 15_000
/** How long the number of drivers shows on the button, and how long until it shows again. */
private const val COUNT_MS = 4_000L
private const val COUNT_EVERY_MS = 26_000L
/** A sheet nobody touches is in the way of the road. */
private const val IDLE_MS = 20_000L

/** The button, and the sheet of things to report: one tap for the usual, two for the rest. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReportButton(watcher: Watcher, modifier: Modifier = Modifier) {
    // The position is taken at the tap on the button, not when the type is chosen.
    var at by remember { mutableStateOf<Fix?>(null) }
    var open by remember { mutableStateOf(false) }
    var otherSide by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf<ReportGroup?>(null) }
    // An unmarked car was chosen: its make is asked for next.
    var unmarked by remember { mutableStateOf(false) }
    // Now and then the button says how many are on the road around, and then is a report button again.
    val drivers = watcher.area.drivers
    var counting by remember { mutableStateOf(false) }
    LaunchedEffect(drivers > 0) {
        while (drivers > 0) {
            counting = true
            delay(COUNT_MS)
            counting = false
            delay(COUNT_EVERY_MS)
        }
        counting = false
    }
    FloatingActionButton(
        onClick = { at = watcher.current(); otherSide = false; group = null; unmarked = false; open = true },
        modifier = modifier,
        containerColor = Color(0xFFEF6C00),
        contentColor = Color.White,
    ) {
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            counting && drivers > 0,
            transitionSpec = {
                (scaleIn(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec())) togetherWith
                    (scaleOut(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()))
            },
            contentAlignment = Alignment.Center,
            label = "drivers",
        ) { count ->
            if (count) {
                val said = pluralStringResource(R.plurals.drivers_around, drivers, drivers)
                Column(
                    Modifier.clearAndSetSemantics { contentDescription = said },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (drivers > 999) "999+" else "$drivers",
                        style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1,
                    )
                    Icon(painterResource(R.drawable.ic_person), null, Modifier.size(16.dp))
                }
            } else {
                Icon(painterResource(R.drawable.ic_report), stringResource(R.string.report))
            }
        }
    }
    if (!open) return
    fun send(kind: Kind, brand: CarBrand? = null) {
        val fix = at ?: return
        open = false
        // Which limit it should be is asked first, as from the sign itself.
        if (kind == Kind.WRONG_LIMIT) watcher.wrongLimit(fix) else watcher.report(kind, fix, otherSide, brand)
    }
    ModalBottomSheet(
        { open = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (at == null) {
                Text(stringResource(R.string.report_no_gps), style = MaterialTheme.typography.headlineSmall)
                return@Column
            }
            val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val chosen = group
            if (unmarked) {
                Brands(if (wide) 4 else 3, back = { unmarked = false }) { send(Kind.POLICE_UNMARKED, it) }
            } else if (chosen == null) {
                LaunchedEffect(otherSide) {
                    delay(IDLE_MS)
                    open = false
                }
                Text(
                    stringResource(R.string.report_title),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                Sides(otherSide) { otherSide = it }
                val tiles = ReportGroup.entries.filter {
                    it != ReportGroup.Other && (it != ReportGroup.Truck || watcher.truck)
                }
                Grid(tiles, if (wide) 6 else 3) { entry, place ->
                    ShapeButton(entry.category, entry.glyph, stringResource(entry.label), place) {
                        if (entry.kinds.size == 1) send(entry.kinds[0]) else group = entry
                    }
                }
                FilledTonalButton(
                    { group = ReportGroup.Other },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.report_more), style = MaterialTheme.typography.titleSmall) }
            } else {
                val pick: (Kind) -> Unit = { if (it == Kind.POLICE_UNMARKED) unmarked = true else send(it) }
                Variants(chosen, if (wide) 4 else 3, back = { group = null }, close = { open = false }, send = pick) {
                    Sides(otherSide) { otherSide = it }
                }
            }
        }
    }
}

/** Which carriageway it is on: two large halves, so the choice can be seen without reading closely. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Sides(other: Boolean, choose: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        ToggleButton(
            checked = !other,
            onCheckedChange = { choose(false) },
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            colors = toggleColours(),
            modifier = Modifier.weight(1f).heightIn(min = 56.dp),
        ) { Text(stringResource(R.string.report_my_side), style = MaterialTheme.typography.titleMedium) }
        ToggleButton(
            checked = other,
            onCheckedChange = { choose(true) },
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            colors = toggleColours(),
            modifier = Modifier.weight(1f).heightIn(min = 56.dp),
        ) { Text(stringResource(R.string.report_opposite), style = MaterialTheme.typography.titleMedium) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.Variants(
    group: ReportGroup, columns: Int, back: () -> Unit, close: () -> Unit, send: (Kind) -> Unit, sides: @Composable () -> Unit,
) {
    val left = remember(group) { Animatable(1f) }
    LaunchedEffect(group) {
        left.animateTo(0f, tween(USUAL_MS, easing = LinearEasing))
        // Where nothing is usual, sending a guess would be worse than sending nothing.
        val usual = group.usual
        if (usual != null) {
            send(usual)
        } else {
            delay(IDLE_MS - USUAL_MS)
            close()
        }
    }
    Heading(stringResource(group.label), back)
    sides()
    group.usual?.let {
        LinearWavyProgressIndicator(progress = { left.value }, Modifier.fillMaxWidth())
        Text(
            stringResource(R.string.report_usual, stringResource(kindLabel(it.wire()))),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
    Grid(group.kinds.toList(), columns) { kind, place ->
        val plain = kind == Kind.WRONG_LIMIT || kind == Kind.MISSING_ROAD
        ShapeButton(
            if (plain) null else kind.category(), kindGlyph(kind.wire()), stringResource(kindLabel(kind.wire())), place,
            usual = kind == group.usual,
        ) { send(kind) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Heading(title: String, back: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(back, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
        }
        Text(
            title,
            Modifier.weight(1f).padding(end = 48.dp),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
        )
    }
}

/** The make of the unmarked car just chosen. It is reported without one if nothing is tapped. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ColumnScope.Brands(columns: Int, back: () -> Unit, send: (CarBrand?) -> Unit) {
    val left = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        left.animateTo(0f, tween(BRAND_MS, easing = LinearEasing))
        send(null)
    }
    Heading(stringResource(R.string.report_brand), back)
    LinearWavyProgressIndicator(progress = { left.value }, Modifier.fillMaxWidth())
    Grid(CarBrand.entries, columns) { brand, place ->
        FilledTonalButton({ send(brand) }, shapes = ButtonDefaults.shapes(), modifier = place.heightIn(min = 56.dp)) {
            Text(stringResource(brandLabel(brand)), style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
    Button(
        { send(null) }, shapes = ButtonDefaults.shapes(),
        modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 56.dp),
    ) { Text(stringResource(R.string.report_brand_unknown), style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun <T> Grid(items: List<T>, columns: Int, item: @Composable (T, Modifier) -> Unit) {
    for (row in items.chunked(columns)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (entry in row) item(entry, Modifier.weight(1f))
            // A short last row keeps the width of the others.
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** A large expressive shape that is the button, with its name under it. It gives under the finger. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ShapeButton(
    category: Category?, glyph: Int, label: String, modifier: Modifier, usual: Boolean = false,
    size: Dp = 84.dp, onClick: () -> Unit,
) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.84f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    Column(
        modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .background(if (usual) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(touch, indication = null, onClickLabel = label, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Badge(category, glyph, size, Modifier.graphicsLayer { scaleX = scale; scaleY = scale })
        Text(
            label,
            Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
            style = MaterialTheme.typography.titleSmallEmphasized,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun badgePolygon(category: Category?): RoundedPolygon = when (category) {
    Category.POLICE -> MaterialShapes.Cookie9Sided
    Category.CAMERA -> MaterialShapes.Square
    Category.CRASH -> MaterialShapes.SoftBurst
    Category.HAZARD -> MaterialShapes.Triangle
    Category.WORKS -> MaterialShapes.Pentagon
    Category.JAM -> MaterialShapes.Cookie4Sided
    Category.DRONE -> MaterialShapes.Clover4Leaf
    Category.TRUCK -> MaterialShapes.Diamond
    null -> MaterialShapes.Circle
}

fun badgeColour(category: Category?): Color = when (category) {
    Category.POLICE -> Color(0xFF1565C0)
    Category.CAMERA -> Color(0xFFC62828)
    Category.CRASH -> Color(0xFFD84315)
    Category.HAZARD -> Color(0xFFEF6C00)
    Category.WORKS -> Color(0xFFE08600)
    Category.JAM -> Color(0xFF6A1B9A)
    Category.DRONE -> Color(0xFF00695C)
    Category.TRUCK -> Color(0xFF5D4037)
    null -> Color(0xFF455A64)
}

/** A category's colour and Material shape with a report's glyph on it; with no category, a map correction. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Badge(category: Category?, glyph: Int, size: Dp, modifier: Modifier = Modifier) {
    val shape = badgePolygon(category).toShape()
    val colour = badgeColour(category)
    // A triangle holds less, and its middle is below the middle of its box.
    val triangle = category == Category.HAZARD
    Box(modifier.size(size).clip(shape).background(colour), contentAlignment = Alignment.Center) {
        Icon(
            painterResource(glyph), null,
            Modifier.size(size * if (triangle) 0.46f else 0.56f).offset(y = if (triangle) size * 0.09f else 0.dp),
            tint = Color.White,
        )
    }
}

/** The glyph of a report type, or of the map's own cameras. */
fun kindGlyph(kind: String): Int = when (kind) {
    "low_bridge", "width_limit", "length_limit" -> R.drawable.ic_g_low_bridge
    "weight_limit" -> R.drawable.ic_g_weight
    "no_trucks", "no_hazmat" -> R.drawable.ic_g_no_trucks
    "parking_full" -> R.drawable.ic_g_parking_full
    "police", "police_hidden", "inspection" -> R.drawable.ic_g_police
    "police_unmarked" -> R.drawable.ic_g_police_unmarked
    "speed_camera", "camera", "red_light" -> R.drawable.ic_g_speed_camera
    "crash" -> R.drawable.ic_g_crash
    "crash_major" -> R.drawable.ic_g_crash_major
    "crash_pile_up" -> R.drawable.ic_g_crash_pile_up
    "stopped_car" -> R.drawable.ic_g_stopped_car
    "object" -> R.drawable.ic_g_object
    "animal" -> R.drawable.ic_g_animal
    "pothole" -> R.drawable.ic_g_pothole
    "ice" -> R.drawable.ic_g_ice
    "fog" -> R.drawable.ic_g_fog
    "flood" -> R.drawable.ic_g_flood
    "lane_blocked" -> R.drawable.ic_g_lane_blocked
    "road_closed" -> R.drawable.ic_g_road_closed
    "jam" -> R.drawable.ic_g_jam
    "standstill" -> R.drawable.ic_g_standstill
    "drone", "drone_declared", "drone_detected" -> R.drawable.ic_g_drone
    "wrong_limit" -> R.drawable.ic_g_wrong_limit
    "missing_road" -> R.drawable.ic_g_missing_road
    else -> R.drawable.ic_g_hazard
}
