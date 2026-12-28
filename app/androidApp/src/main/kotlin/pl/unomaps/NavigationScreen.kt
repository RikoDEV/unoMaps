package pl.unomaps

import androidx.compose.ui.unit.DpSize
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.withFrameNanos
import androidx.compose.material3.DropdownMenuItem
import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Date
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.Route
import uniffi.ferrostar.TripState
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.cellsAlong

private fun feature(type: String, coordinates: JSONArray, index: Int = 0) = JSONObject()
    .put("type", "Feature")
    .put("properties", JSONObject().put("i", index))
    .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates))

private fun GeographicCoordinate.pair() = JSONArray(listOf(lng, lat))

private fun collection(features: List<JSONObject>) =
    JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString()

private fun lines(routes: List<Pair<Int, List<GeographicCoordinate>>>) = collection(
    routes.filter { it.second.size >= 2 }.map { (i, line) -> feature("LineString", JSONArray(line.map { it.pair() }), i) },
)

internal val Route.seconds get() = steps.sumOf { it.duration }

/**
 * The route, the others on offer (grey, and picked by a tap), traffic, lights, the destination and reports. Call inside
 * the map's content.
 */
@Composable
fun RouteContent(
    navigator: Navigator,
    offered: List<Route>,
    current: List<GeographicCoordinate>,
    choosing: Boolean,
    destination: Place,
    traffic: List<Congestion>,
    small: Boolean,
    dark: Boolean,
) {
    val lights = remember(navigator.roads) { signals(navigator.roads) }
    val lamp = painterResource(R.drawable.ic_signal)
    // A route is thousands of points and the screen over it changes every second: its shapes are made only when it does.
    val driving = navigator.driving
    val chosen = navigator.chosen
    val grey = rememberGeoJsonSource(
        remember(offered, choosing, driving, chosen) {
            GeoJsonData.JsonString(
                if (!choosing) collection(emptyList())
                else lines(offered.withIndex().filter { driving || it.index != chosen }.map { it.index to it.value.geometry }),
            )
        },
    )
    BelowRoadNames {
        LineLayer(id = "others-edge", source = grey, color = const(Color(0xFF6B7280)), width = const(10.dp))
        LineLayer(
            id = "others",
            source = grey,
            color = const(Color(0xFFB9C0CC)),
            width = const(7.dp),
            hitPadding = 16.dp,
            onClick = { features ->
                features.firstOrNull()?.properties?.get("i")?.jsonPrimitive?.int?.let { i ->
                    if (navigator.driving) offered.getOrNull(i)?.let(navigator::switchTo) else navigator.choose(i)
                }
                ClickResult.Consume
            },
        )
    }
    val line = rememberGeoJsonSource(remember(current) { GeoJsonData.JsonString(lines(listOf(0 to current))) })
    // Under the route: beside it the other ways' traffic shows, and along it the route takes the colours itself.
    TrafficLayers(traffic)
    BelowRoadNames {
        LineLayer(id = "route-edge", source = line, color = const(RouteEdge), width = const(if (choosing) 10.dp else 16.dp))
        LineLayer(id = "route", source = line, color = const(RouteColour), width = const(if (choosing) 7.dp else 12.dp))
    }
    val path = remember(current) { current.map { Point(it.lat, it.lng) } }
    val seen = if (navigator.driving) navigator.routeWatch.drive else navigator.routeWatch.offered[navigator.preview]
    RouteTraffic("route", path, seen?.parts.orEmpty(), if (choosing) 7.dp else 12.dp)
    val posts = rememberGeoJsonSource(
        remember(lights, choosing, small) {
            GeoJsonData.JsonString(
                collection(
                    if (choosing || small) emptyList() else lights.map { feature("Point", JSONArray(listOf(it.lon, it.lat))) },
                ),
            )
        },
    )
    SymbolLayer(id = "signals", source = posts, minZoom = 14f, iconImage = image(lamp), iconAllowOverlap = const(true))
    // Where a route not yet driven sets off from; on the way the car says that.
    val from = current.firstOrNull()?.takeIf { !navigator.driving }
    SymbolLayer(
        id = "origin",
        source = rememberGeoJsonSource(
            GeoJsonData.JsonString(
                collection(listOfNotNull(from).map { feature("Point", JSONArray(listOf(it.lng, it.lat))) }),
            ),
        ),
        iconImage = image(HerePainter, DpSize(20.dp, 20.dp)), iconAllowOverlap = const(true),
    )
    // Over a whole route, only what stands on it.
    val line2 = remember(current, choosing) { if (choosing) current.map { Point(it.lat, it.lng) } else emptyList() }
    val along = rememberAlongRoute(line2, navigator.trucks.driving, stringResource(R.string.category_fuel))
    // The small window has room for the route and its warnings only.
    PlaceLayers("along", if (small) emptyList() else along.map { it.place }, dark, size = 20.dp, named = false)
    ReportLayers(
        if (choosing) navigator.watcher.area.along(seen) else navigator.watcher.area,
        // Those along the whole route, as the chips count them: the area round the car ends long before it does.
        only = if (choosing) remember(seen) { seen?.found.orEmpty().map { it.heard } } else null,
    )
    // Above all else. Without a mark, the turn off the road into a stop looks like a mistake in the route.
    EndMarks(navigator.waypointList(), dark, small)
}

/** With the section control of a whole route: the area round the car ends long before the route does. */
private fun Area.along(route: Obstacles?): Area = copy(sections = route?.measured.orEmpty().map { it.section })

/** The route preview and the drive itself. Shown while the navigator has a destination. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NavigationScreen(navigator: Navigator, dark: Boolean, inPictureInPicture: Boolean) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val style = rememberStyle(dark, navigator.look, navigator.buildings, marked = true)
    val destination = navigator.destination ?: return
    val trip = navigator.state.tripState as? TripState.Navigating
    val me = trip?.snappedUserLocation
    val others = navigator.others
    // Picking another route mid-drive looks like the preview: everything from above, with times.
    val choosing = !navigator.driving || others != null
    val offered: List<Route> = if (navigator.driving) others.orEmpty() else navigator.routes
    val current = if (navigator.driving) navigator.state.routeGeometry else navigator.preview?.geometry.orEmpty()

    // Asked for during a drive, the list shows which of its routes is the one already being driven.
    val driven = remember(others) {
        if (others == null) -1 else {
            val line = current.map { Point(it.lat, it.lng) }
            offered.indexOfFirst { route -> sameWay(route.geometry.map { Point(it.lat, it.lng) }, line) }
        }
    }
    // Around the car and all along the route.
    val alongRoute = remember(current) { cellsAlong(current.map { Geo(it.lat, it.lng) }) }
    val traffic = rememberTraffic(
        navigator.watcher.community, navigator.showTraffic && !inPictureInPicture, { alongRoute },
    ) { listOfNotNull(navigator.here?.let { Point(it.lat, it.lon) }) }
    var following by remember { mutableStateOf(true) }
    var cards by remember { mutableStateOf(Rect.Zero) }
    var sheetHeight by remember { mutableIntStateOf(0) }
    var mapHeight by remember { mutableIntStateOf(0) }
    var cardHeight by remember { mutableIntStateOf(0) }
    // Pulled up, the sheet lists the routes as well as the chosen one.
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val pose = remember { mutableStateOf<Pose?>(null) }
    var facts by remember { mutableStateOf(emptyList<RoadFact>()) }
    val map = onSharedMap("route") {
        RouteContent(
            navigator, offered, current, choosing, destination, traffic, small = inPictureInPicture, dark,
        )
        // Also while the stops of a drive are being looked over: it is where the route starts.
        if (!(navigator.driving && following && others == null)) CarLayer({ pose.value }, inPictureInPicture)
    }

    // All the routes on offer, clear of the panel.
    LaunchedEffect(offered, choosing, sheetHeight, cardHeight) {
        val geometry = offered.flatMap { it.geometry }
        if (!choosing || geometry.isEmpty()) return@LaunchedEffect
        // The panels have to be measured before the map knows how much of itself they cover.
        repeat(2) { withFrameNanos { } }
        // The driving camera leans, turns and sits off centre; none of that belongs on an overview.
        map.setCameraPosition(map.cameraPosition.copy(bearing = 0.0, pitch = 0.0, padding = DpPadding.Zero))
        map.level()
        map.animateCameraToBounds(
            BoundingBox(
                southwest = Position(geometry.minOf { it.lng }, geometry.minOf { it.lat }),
                northeast = Position(geometry.maxOf { it.lng }, geometry.maxOf { it.lat }),
            ),
            CameraFit(
                fitPadding = if (landscape) DpPadding(left = 60.dp, top = 60.dp, right = 460.dp, bottom = 60.dp)
                else DpPadding(left = 48.dp, top = 48.dp, right = 48.dp, bottom = 40.dp),
            ),
        )
    }

    val follow = navigator.driving && following && others == null
    val shown = rememberGlide(
        map, me?.coordinates?.lat, me?.coordinates?.lng, me?.courseOverGround?.degrees?.toDouble(),
        follow, inPictureInPicture, mapHeight, landscape, shown = pose,
    ) { if (navigator.driving) current.map { Point(it.lat, it.lng) } else emptyList() }
    DisposableEffect(navigator.driving, navigator.keepScreenOn) {
        view.keepScreenOn = navigator.driving && navigator.keepScreenOn
        if (navigator.driving) following = true
        onDispose { view.keepScreenOn = false }
    }

    var pending by remember { mutableStateOf<Boolean?>(null) }
    fun located() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    fun go(simulate: Boolean) {
        navigator.start(simulate)
    }
    val locating = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pending?.let(::go)
        pending = null
    }
    // Android does not allow a location service without the location permission, not even for a simulation.
    fun startWhenAllowed(simulate: Boolean) {
        if (located()) {
            go(simulate)
        } else {
            pending = simulate
            locating.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    LaunchedEffect(navigator.startAsked, navigator.preview) {
        if (navigator.startAsked && navigator.preview != null) {
            navigator.started()
            startWhenAllowed(false)
        }
    }

    BackHandler(!navigator.driving || others != null) {
        if (others != null) navigator.keepRoute() else navigator.leave()
    }

    val look: (Spot) -> Unit = {
        following = false
        scope.launch { map.lookAt(it) }
    }

    val turn = navigator.turn
    val away = trip?.progress?.distanceToNextManeuver
    val lanesDue = turn != null && away != null && away <= laneDistance(turn, navigator.speed)
    // A bar of lanes only where there is a choice to make.
    val lanes = turn?.lanes?.takeIf { lanesDue && it.size >= 2 && !it.all(Lane::good) }.orEmpty()

    Box(Modifier.fillMaxSize().onSizeChanged { mapHeight = it.height }) {
        val sheet = with(density) { sheetHeight.toDp() }
        MapUnder(
            // Keeps the map's credits above the bottom panel, as its licence requires.
            viewportInsets = when {
                inPictureInPicture -> PaddingValues(top = 40.dp, bottom = SmallPanelHeight)
                // The panel is at the right in landscape.
                landscape -> PaddingValues(end = 420.dp)
                else -> PaddingValues(
                    top = if (navigator.driving && others == null) 0.dp else with(density) { cardHeight.toDp() },
                    bottom = sheet,
                )
            },
            overlay = { if (!inPictureInPicture) Credits() },
            // Only the places of the route while it is being put together: no others to mistake for its stops.
            // Nor in the small window, which has no room for them.
            places = !choosing && !inPictureInPicture,
            // A drag hands the map to the user; the re-centre button gives it back. On the map itself, not the whole
            // screen, so that a swipe on a card over it is not taken for one.
            interactions = MapInteractions {
                callbacks {
                    click {
                        onUnhandled { event ->
                            facts = map.tapped(event)?.let { (at, reach) ->
                                val area = navigator.watcher.area
                                if (choosing) {
                                    // As drawn: over a whole route, only what stands on it.
                                    val offer = if (navigator.driving) navigator.routeWatch.drive
                                    else navigator.routeWatch.offered[navigator.preview]
                                    factsAt(at, reach, area.along(offer), traffic, offer?.found.orEmpty().map { it.heard })
                                } else {
                                    factsAt(at, reach, area, traffic)
                                }
                            }.orEmpty()
                            ClickResult.Pass
                        }
                    }
                }
            },
            onDrag = { following = false },
        )
        // Drawn over the map, at the screen position the camera gives it.
        if (others == null && follow) CarMarker(map, { shown.value }, inPictureInPicture)

        if (inPictureInPicture) {
            SmallGuidance(navigator, trip, lanes)
            return@Box
        }
        // The panel is at the right in landscape.
        if (follow) ComingMark(
            map, navigator.watcher, { shown.value }, cards, right = if (landscape) 420.dp else 0.dp, onLook = look,
        )

        if (choosing) {
            RouteLabels(map, offered, navigator::seconds, picked = if (navigator.driving) driven else navigator.chosen) { i ->
                if (navigator.driving) navigator.switchTo(offered[i]) else navigator.choose(i)
            }
        }

        val column = Modifier.widthIn(max = if (landscape) 420.dp else Dp.Unspecified).fillMaxWidth()
        if (navigator.driving && others == null) {
            Column(
                column.align(Alignment.TopStart).statusBarsPadding().padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                var listed by remember { mutableStateOf(false) }
                // The fuel button is as tall as the banner, with lanes or without.
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                trip?.visualInstruction?.let { instruction ->
                    val next = instruction.primaryContent
                    val exitNumber = trip.remainingSteps.getOrNull(1)?.roundaboutExitNumber?.toInt()
                    TurnBanner(
                        modifier = Modifier.weight(1f),
                        angle = turnAngle(next.maneuverModifier?.name),
                        distance = formatDistance(trip.progress.distanceToNextManeuver),
                        // The library's last instruction is the arrival sentence, shown long before arriving.
                        road = if (next.maneuverType != ManeuverType.ARRIVE) next.text
                        else navigator.stops.firstOrNull()?.name ?: destination.name,
                        note = when {
                            exitNumber != null -> stringResource(R.string.roundabout_exit, exitNumber)
                            lanesDue -> turn?.places
                            else -> null
                        },
                        exit = turn?.exit?.takeIf { lanesDue }?.let { stringResource(R.string.exit_number, it) },
                        lanes = lanes,
                        shield = turn?.roads?.takeIf { lanesDue },
                        blueShield = turn?.blueSign == true,
                    )
                }
                val coming = navigator.ahead.next
                // The next filling station on the button; a rest area or toll gate where none is known.
                (coming.firstOrNull { it.kind == AheadKind.Fuel } ?: coming.firstOrNull())?.let { first ->
                    AheadButton(first, Modifier.fillMaxHeight()) { listed = !listed }
                }
                }
                if (listed && navigator.ahead.next.isNotEmpty()) {
                    // Out of the way again by itself: nothing here is worth a long look while driving.
                    LaunchedEffect(Unit) {
                        delay(12_000)
                        listed = false
                    }
                    AheadCard(
                        navigator.ahead.next,
                        canAdd = { it !in navigator.stops && navigator.stops.size < MAX_STOPS },
                        onAdd = { navigator.addStop(it); listed = false },
                        onClose = { listed = false },
                    )
                }
                if (navigator.state.isCalculatingNewRoute) Toast(stringResource(R.string.rerouting))
                if (navigator.state.tripState is TripState.Complete) Toast(stringResource(R.string.arrived))
                DriveCards(navigator.watcher, Modifier.onGloballyPositioned { cards = it.boundsInRoot() }, onLook = look) {
                    SpeedPill(
                        navigator.speed, navigator.limit, navigator.colour, navigator.watcher.far,
                        navigator.overtakingBanned, look, onWrongLimit = navigator.watcher::wrongLimit
                    )
                }
                RoadFacts(facts, { facts = emptyList() })
            }
        }

        // In landscape the list of places is in the panel at the side, until a drive's stops are being edited.
        if (!navigator.driving && !landscape || others != null) {
            Waypoints(
                navigator,
                Modifier.widthIn(max = if (landscape) 380.dp else Dp.Unspecified)
                    .align(if (landscape) Alignment.TopStart else Alignment.TopCenter)
                    .onSizeChanged { cardHeight = it.height }.statusBarsPadding().padding(8.dp),
                maxRows = if (landscape) 150.dp else 288.dp,
                onBack = { if (navigator.driving) navigator.keepRoute() else navigator.leave() },
                total = if (!navigator.driving) null else trip?.progress?.let {
                    stringResource(
                        R.string.whole_trip, formatDuration(it.durationRemaining + navigator.routeWatch.delayAhead),
                        formatDistance(it.distanceRemaining),
                    )
                },
                onDone = if (navigator.driving) navigator::keepRoute else null,
            )
        }

        // With no warnings to put it under, below the list of places.
        if (!navigator.driving || others != null) {
            RoadFacts(
                facts, { facts = emptyList() },
                column.align(Alignment.TopStart).padding(top = if (landscape) 0.dp else with(density) { cardHeight.toDp() })
                    .padding(8.dp),
            )
        }

        Column(column.align(Alignment.BottomEnd), horizontalAlignment = Alignment.End) {
            if (navigator.driving && others == null) {
                // The question takes the buttons' place for the few seconds it is up.
                AskCard(navigator.watcher, Modifier.padding(horizontal = 6.dp).padding(bottom = 6.dp))
                // Re-centre beside the buttons, not under them: appearing, it must not move them.
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp)) {
                    if (navigator.watcher.ask == null) Column(
                        Modifier.align(Alignment.BottomEnd),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        SoundButton(navigator)
                        ReportButton(navigator.watcher)
                    }
                    if (!following) {
                        ExtendedFloatingActionButton(
                            onClick = { following = true },
                            icon = { Icon(painterResource(R.drawable.ic_navigation), null) },
                            text = { Text(stringResource(R.string.recentre)) },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
                Notice(navigator.watcher, Modifier.padding(bottom = 6.dp))
                Box(Modifier.fillMaxWidth().padding(horizontal = 48.dp).padding(bottom = 4.dp), Alignment.Center) {
                    navigator.roadName?.takeIf { trip != null }?.let { RoadName(it) }
                }
            }
            val several = !navigator.driving && !landscape && navigator.routes.size > 1
            // With the stops being edited there is a sheet only where there are routes to choose among.
            val panel = others == null || others.size > 1
            SideEffect { if (!panel) sheetHeight = 0 }
            if (panel) Sheet(
                Modifier.onSizeChanged { sheetHeight = it.height },
                handle = !navigator.driving,
                // A route still only offered can be pulled away; one being driven stays.
                pull = if (navigator.driving || landscape) null else SheetPull(
                    full = expanded, onFull = if (several) { it -> expanded = it } else null, onClose = navigator::leave,
                ),
            ) {
                when {
                    !navigator.driving -> Preview(navigator, destination, ::startWhenAllowed, expanded, landscape)
                    others != null -> RouteList(
                        others, navigator.routeWatch, chosen = driven, offline = navigator.routedByPhone,
                    ) { navigator.switchTo(others[it]) }
                    else -> {
                        navigator.routeWatch.faster?.let { found ->
                            FasterWay(found.saves, { navigator.switchTo(found.route) }) {
                                navigator.routeWatch.faster = null
                            }
                        }
                        TripBar(navigator, trip)
                    }
                }
            }
        }
    }
}

/** A bubble with the driving time on each route; tapping one picks it. */
@Composable
private fun RouteLabels(
    map: MapState, routes: List<Route>, seconds: (Route) -> Double, picked: Int, onPick: (Int) -> Unit,
) {
    val points = remember(routes) {
        val lines = routes.map { route -> route.geometry.map { Point(it.lat, it.lng) } }
        lines.mapIndexed { i, line -> labelPoint(line, lines.filterIndexed { j, _ -> j != i }) }
    }
    val viewport = map.viewport ?: return
    val placed = mutableListOf<Pair<Dp, Dp>>()
    points.forEachIndexed { i, point ->
        val at = point?.let { viewport.screenLocationFromPosition(Position(longitude = it.lon, latitude = it.lat)) }
            ?: return@forEachIndexed
        var y = at.y
        while (placed.any { (x, taken) -> abs((x - at.x).value) < 90 && abs((taken - y).value) < 46 }) y -= 46.dp
        placed += at.x to y
        Surface(
            onClick = { onPick(i) },
            modifier = Modifier.offset(at.x - 36.dp, y - 40.dp),
            shape = RoundedCornerShape(14.dp, 14.dp, 14.dp, 2.dp),
            color = if (i == picked) RouteColour else MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = if (i == picked) Color.White else MaterialTheme.colorScheme.onSurface,
            shadowElevation = 6.dp,
        ) {
            Text(
                formatDuration(seconds(routes[i])),
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Time left, large; distance and arrival under it; other routes on one side and the way out on the other. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TripBar(navigator: Navigator, trip: TripState.Navigating?) {
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth()) {
        FilledTonalIconButton(
            onClick = navigator::findOthers,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.align(Alignment.CenterStart).size(44.dp),
        ) { Icon(painterResource(R.drawable.ic_alt_routes), stringResource(R.string.other_routes), Modifier.size(22.dp)) }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            trip?.progress?.let { progress ->
                val delayed = navigator.routeWatch.delayAhead
                val left = progress.durationRemaining + delayed
                val arrival = Date(System.currentTimeMillis() + (left * 1000).toLong())
                Text(
                    formatDuration(left),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    // Red once jams cost more than a couple of minutes.
                    color = if (delayed >= 120) MaterialTheme.colorScheme.error else fastColour(),
                )
                Text(
                    "${formatDistance(progress.distanceRemaining)}  •  ${DateFormat.getTimeFormat(context).format(arrival)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Button(
            onClick = navigator::leave,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.align(Alignment.CenterEnd).heightIn(min = 44.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) { Text(stringResource(R.string.stop_navigation), style = MaterialTheme.typography.titleSmall) }
    }
}

/** The green of a good time, light enough to read on the dark panel. */
@Composable
fun fastColour() =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFF81C995) else Color(0xFF188038)

private fun icon(kind: AheadKind) = when (kind) {
    AheadKind.Fuel -> R.drawable.ic_fuel
    AheadKind.Rest -> R.drawable.ic_parking
    AheadKind.Toll -> R.drawable.ic_toll
}

private fun label(kind: AheadKind) = when (kind) {
    AheadKind.Fuel -> R.string.category_fuel
    AheadKind.Rest -> R.string.ahead_rest
    AheadKind.Toll -> R.string.ahead_toll
}

/** What comes next on the route, beside the turn banner. */
@Composable
internal fun AheadButton(next: Upcoming, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.widthIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painterResource(icon(next.kind)), stringResource(label(next.kind)),
                Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary,
            )
            Text(formatDistance(next.far), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
    }
}

/** The next filling station, rest area and toll gate, and the way to make one of the first two a stop. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AheadCard(coming: List<Upcoming>, canAdd: (Place) -> Boolean, onAdd: (Place) -> Unit, onClose: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp)) {
            Column(Modifier.weight(1f)) {
                coming.forEach { next ->
                    Row(
                        Modifier.heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            painterResource(icon(next.kind)), stringResource(label(next.kind)),
                            Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                next.place.name, style = MaterialTheme.typography.titleMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                stringResource(R.string.in_distance, formatDistance(next.far)),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (next.kind != AheadKind.Toll && canAdd(next.place)) {
                            FilledTonalIconButton({ onAdd(next.place) }, shapes = IconButtonDefaults.shapes()) {
                                Icon(painterResource(R.drawable.ic_s_add), stringResource(R.string.add_stop))
                            }
                        }
                    }
                }
            }
            IconButton(onClose, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel)) }
        }
    }
}

/** Each route on offer: its time, how it compares with the fastest, its length, arrival and main road. */
@Composable
private fun RouteList(
    routes: List<Route>, watch: RouteWatch, chosen: Int, offline: Boolean, onPick: (Int) -> Unit,
) {
    val context = LocalContext.current
    val fastest = routes.minOfOrNull { watch.seconds(it) } ?: return
    Column(
        Modifier.heightIn(max = 172.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        routes.forEachIndexed { i, route ->
            val seconds = watch.seconds(route)
            val extra = seconds - fastest
            val quickest = formatDuration(seconds) == formatDuration(fastest)
            val arrival = Date(System.currentTimeMillis() + (seconds * 1000).toLong())
            val road = mainRoad(route.steps.map { it.roadName to it.distance })
            Surface(
                onClick = { onPick(i) },
                shape = MaterialTheme.shapes.large,
                color = if (i == chosen) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(formatDuration(seconds), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            // By the minutes shown, so that 37 and 38 are not both called the fastest.
                            if (quickest) stringResource(R.string.fastest)
                            else stringResource(R.string.slower, formatDuration(extra.coerceAtLeast(60.0))),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (quickest) fastColour() else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        listOfNotNull(
                            formatDistance(route.distance),
                            DateFormat.getTimeFormat(context).format(arrival),
                            road?.let { stringResource(R.string.via, it) },
                        ).joinToString("  •  "),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    watch.offered[route]?.let { ObstacleChips(it) }
                }
            }
        }
    }
    Text(
        stringResource(if (offline) R.string.route_without_traffic else R.string.no_live_traffic),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Waypoints(
    navigator: Navigator,
    modifier: Modifier = Modifier,
    maxRows: Dp = Dp.Unspecified,
    onBack: (() -> Unit)? = null,
    total: String? = null,
    onDone: (() -> Unit)? = null,
) = WaypointCard(
    navigator.waypointList(),
    onEdit = { navigator.askStop(it) },
    onRemove = navigator::removeWaypoint,
    onMove = navigator::moveWaypoint,
    modifier = modifier,
    maxRows = maxRows,
    onBack = onBack,
    // A route with one place to go is added to from the panel below, unless there is none, as on a drive.
    onAdd = if (navigator.stops.size < MAX_STOPS && (navigator.driving || navigator.stops.isNotEmpty())) {
        { navigator.askStop() }
    } else null,
    total = total,
    onDone = onDone,
)

/** The routes before setting off: the chosen one in figures, and what can be done with it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.Preview(
    navigator: Navigator, destination: Place, start: (Boolean) -> Unit, expanded: Boolean, landscape: Boolean,
) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            navigator.trucks.current?.takeIf { navigator.trucks.driving }?.let { stringResource(R.string.drive_truck) }
                ?: stringResource(R.string.drive_car),
            Modifier.weight(1f).padding(start = 4.dp),
            style = MaterialTheme.typography.titleLargeEmphasized,
        )
        var options by remember { mutableStateOf(false) }
        Box {
            FilledTonalIconButton({ options = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(painterResource(R.drawable.ic_tune), stringResource(R.string.route_options))
            }
            FloatingMenu(options, { options = false }) {
                listOf(
                    Triple(R.string.avoid_tolls, navigator.avoidTolls, navigator::toggleAvoidTolls),
                    Triple(R.string.avoid_motorways, navigator.avoidMotorways, navigator::toggleAvoidMotorways),
                    Triple(R.string.avoid_ferries, navigator.avoidFerries, navigator::toggleAvoidFerries),
                    Triple(R.string.avoid_unpaved, navigator.avoidUnpaved, navigator::toggleAvoidUnpaved),
                ).forEach { (label, on, toggle) ->
                    DropdownMenuItem(
                        { Text(stringResource(label)) }, { options = false; toggle() },
                        trailingIcon = if (on) {
                            { Icon(painterResource(R.drawable.ic_check), null) }
                        } else null,
                    )
                }
            }
        }
        FilledTonalIconButton({ context.share(destination) }, shapes = IconButtonDefaults.shapes()) {
            Icon(painterResource(R.drawable.ic_s_share), stringResource(R.string.share))
        }
        FilledTonalIconButton(navigator::leave, shapes = IconButtonDefaults.shapes()) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
        }
    }
    Column(
        if (landscape) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (landscape) Waypoints(navigator)
        if (navigator.loading) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
        navigator.failed?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        navigator.preview?.let { route ->
            val fastest = navigator.routes.minOf(navigator::seconds)
            val seconds = navigator.seconds(route)
            // By the minutes shown, so that 37 and 38 are not both called the fastest.
            val quickest = formatDuration(seconds) == formatDuration(fastest)
            val road = mainRoad(route.steps.map { it.roadName to it.distance })
            val arrival = Date(System.currentTimeMillis() + (seconds * 1000).toLong())
            if (navigator.unpavedAnyway) {
                Text(stringResource(R.string.unpaved_anyway), color = MaterialTheme.colorScheme.error)
            }
            val note = stringResource(if (navigator.routedByPhone) R.string.route_without_traffic else R.string.no_live_traffic)
            RouteSummary(
                formatDuration(seconds),
                formatDistance(route.distance),
                quickest,
                listOfNotNull(
                    if (quickest) stringResource(R.string.fastest_route)
                    else stringResource(R.string.slower, formatDuration((seconds - fastest).coerceAtLeast(60.0))),
                    road?.let { stringResource(R.string.via, it) },
                ).joinToString(" · "),
                stringResource(R.string.arrive_at, DateFormat.getTimeFormat(context).format(arrival)) + " · " + note,
            )
            navigator.routeWatch.offered[route]?.let { ObstacleChips(it, Modifier.padding(horizontal = 4.dp)) }
        }
        navigator.trucks.current?.let { truck -> navigator.preview?.let { TruckSummary(truck, it, navigator.truckCheck) } }
        if ((expanded || landscape) && navigator.routes.size > 1) {
            RouteList(
                navigator.routes, navigator.routeWatch, navigator.chosen, navigator.routedByPhone, navigator::choose,
            )
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        if (navigator.preview != null) {
            Button(onClick = { start(false) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 44.dp)) {
                Icon(painterResource(R.drawable.ic_navigation), null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(R.string.start), style = MaterialTheme.typography.titleMedium)
            }
        }
        // With several stops the list itself offers another.
        if (navigator.stops.isEmpty()) {
            FilledTonalButton({ navigator.askStop() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 44.dp)) {
                Icon(painterResource(R.drawable.ic_s_add), null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(R.string.add_stops))
            }
        }
        if (navigator.preview != null) {
            FilledTonalButton({ start(true) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 44.dp)) {
                Text(stringResource(R.string.simulate))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RoundButton(icon: Int, label: Int, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        shapes = IconButtonDefaults.shapes(),
        modifier = Modifier.size(44.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) { Icon(painterResource(icon), stringResource(label), Modifier.size(22.dp)) }
}

@Composable
fun RoadName(road: String) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLowest, shadowElevation = 4.dp) {
        Text(
            road,
            Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What fits in the picture-in-picture window: the next turn, its lanes and the speed. */
@Composable
private fun SmallGuidance(navigator: Navigator, trip: TripState.Navigating?, lanes: List<Lane>) {
    Column(Modifier.fillMaxSize()) {
        trip?.visualInstruction?.primaryContent?.let { next ->
            Surface(Modifier.fillMaxWidth(), color = Banner, contentColor = Color.White) {
                Column {
                    Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TurnArrow(turnAngle(next.maneuverModifier?.name), Color.White, 24.dp)
                        Text(
                            formatDistance(trip.progress.distanceToNextManeuver),
                            Modifier.padding(start = 6.dp),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (lanes.isNotEmpty()) LaneBar(lanes, 16.dp, Modifier.fillMaxWidth().background(BannerStrip).padding(3.dp))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        SmallPanel(navigator)
    }
}
