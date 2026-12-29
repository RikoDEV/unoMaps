package pl.unomaps

import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.withFrameNanos
import java.time.LocalDateTime
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import android.content.res.Configuration
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.LocationIndicatorLayer
import org.maplibre.compose.location.BearingUpdate
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationTrackingEffect
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.location.updateCamera
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.DMS
import org.maplibre.spatialk.units.International
import uniffi.unomaps_core.cellsIn


/** Metres a second: faster than walking, so the car is being driven. */
private const val MOVING = 4.0
/** Metres between the positions a heading is taken from, and how long without one counts as standing. */
private const val STEP = 5.0
private const val STOPPED = 5_000L
private const val BACK_TO_DRIVING = 10_000L

/** About 300 m, so that a single result is not zoomed to street furniture. */
private const val MARGIN = 0.003

/** How many results of a kind the map is moved to show at once. */
private const val FRAMED = 10

internal fun Position.toPoint() = Point(latitude, longitude)

private fun Point.toPosition() = Position(longitude = lon, latitude = lat)

private fun lineJson(line: List<Point>): String = JSONObject()
    .put("type", "Feature")
    .put("properties", JSONObject())
    .put(
        "geometry",
        JSONObject().put("type", "LineString").put("coordinates", JSONArray(line.map { JSONArray(listOf(it.lon, it.lat)) })),
    )
    .toString()

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun MapScreen(
    model: MapViewModel,
    dark: Boolean,
    onRoute: (Place, Point) -> Unit,
    navigator: Navigator,
    onDrive: () -> Unit,
    /** A search a shortcut asked for. */
    ask: Ask? = null,
    onAsked: () -> Unit = {},
) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var trips by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val style = rememberStyle(dark, navigator.look, navigator.buildings, marked = true)
    val location = rememberLocationState()
    val here = location.lastLocation?.position
    // On until the user moves the map, so the app opens where they are once location is allowed.
    LaunchedEffect(here == null) { here?.let { model.moveSun(it.toPoint()) } }
    var follow by rememberSaveable { mutableStateOf(true) }
    // Picking a stop: the map of a route already under way, not a place to drive off from.
    val adding = navigator.addingStop
    val asDriving = navigator.autoDrive && !adding
    val corridor = remember(adding) { if (adding) navigator.corridor() else emptyList() }
    LaunchedEffect(adding) {
        if (adding) model.clear()
        model.corridor = corridor
    }
    var mapHeight by remember { mutableIntStateOf(0) }

    var seen by remember { mutableStateOf<Point?>(null) }
    var onScreen by remember { mutableStateOf<List<String>>(emptyList()) }
    val traffic = rememberTraffic(navigator.watcher.community, navigator.showTraffic, { onScreen }) { listOfNotNull(seen) }
    val pose = remember { mutableStateOf<Pose?>(null) }
    var facts by remember { mutableStateOf(emptyList<RoadFact>()) }
    val map = onSharedMap("home") {
        // Before the pins, so that the car never hides a place.
        if (asDriving && !follow) CarLayer({ pose.value }, false)
        // The one looked at is drawn by itself, larger.
        val selected = model.selected
        PlaceLayers(
            "results", model.results.filterNot { selected != null && it.sameSpot(selected) }, dark,
            look = { if (model.showingSaved) PlaceLook.Saved else lookOf(it.kind) },
            onPick = model::select,
        )
        PlaceLayers("selected", listOfNotNull(selected), dark, size = 42.dp)
        TrafficLayers(traffic)
        if (corridor.size > 1) {
            val ahead = rememberGeoJsonSource(GeoJsonData.JsonString(lineJson(corridor)))
            // Under the names and the pins, as a route is everywhere else.
            BelowRoadNames { LineLayer(id = "ahead", source = ahead, color = const(Color(0xFF3B2BDB)), width = const(5.dp)) }
        }
        if (!asDriving) LocationIndicatorLayer(id = "me", locationState = location)
    }

    fun centre() = map.cameraPosition.center.toPoint()

    // The point under the pin in the middle of the screen, which is not where the camera counts its centre: that
    // leaves out what the search field and the sheet cover.
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    val screen = LocalDensity.current
    fun underPin(): Point = map.viewport?.positionFromScreenLocation(
        with(screen) { DpOffset(mapSize.width.toDp() / 2, mapSize.height.toDp() / 2) },
    )?.toPoint() ?: centre()

    fun goTo(point: Point) {
        follow = false
        focus.clearFocus()
        scope.launch {
            map.animateCamera(CameraUpdate(center = point.toPosition(), zoom = 16.0, pitch = 0.0, padding = DpPadding.Zero))
        }
    }

    // What has been written about what is on the sheet: the place looked at, or else the places listed.
    LaunchedEffect(model.results, model.selected?.point) {
        val shown = model.selected?.let(::listOf) ?: model.results
        model.reviews.load(shown.filter(::reviewable).map { it.point })
    }
    LaunchedEffect(model.results.map { it.point }) { model.loadStations(model.results) }

    // Changes only: the map may have been dragged on the screen before this one.
    LaunchedEffect(Unit) {
        snapshotFlow { map.cameraMoveReason }.drop(1).collect { if (it == CameraMoveReason.Gesture) follow = false }
    }
    // What driving or a route's overview left on the camera: its tilt, its turn, its padding.
    LaunchedEffect(Unit) { map.level() }
    val fix = location.lastLocation
    val at = fix?.position.takeIf { asDriving }
    // Which way and how fast, worked out from the movement where the fix does not say.
    var from by remember { mutableStateOf<Pair<Point, Long>?>(null) }
    var course by remember { mutableStateOf(navigator.lastBearing) }
    var pace by remember { mutableStateOf(0.0) }
    LaunchedEffect(fix) {
        val now = fix?.position?.toPoint() ?: return@LaunchedEffect
        val time = SystemClock.elapsedRealtime()
        val last = from
        val moved = last?.let { distanceMetres(it.first, now) } ?: 0.0
        if (last == null) {
            from = now to time
        } else if (moved > STEP) {
            pace = fix.distancePerSecond?.toDouble(International.Meters) ?: (moved * 1000 / (time - last.second))
            course = fix.course?.let { (it - Bearing.North).toDouble(DMS.Degrees) } ?: heading(last.first, now)
            from = now to time
        } else if (time - last.second > STOPPED) {
            pace = 0.0
        }
        // No more positions at all is standing still too.
        delay(STOPPED)
        pace = 0.0
    }
    val shown = rememberGlide(
        map, at?.latitude, at?.longitude, course, follow, small = false, mapHeight, landscape, shown = pose,
        held = mapHeld(),
    )
    LocationTrackingEffect(location, enabled = follow && !asDriving) {
        // The first fix also zooms in from the whole-city view; after that the user's zoom stands.
        if (previousLocation == null) {
            map.animateCamera(CameraUpdate(center = currentLocation.position, zoom = 15.0))
        } else {
            updateCamera(map, updateBearing = BearingUpdate.Ignore)
        }
    }
    fun leaveAdding() {
        model.clear()
        model.corridor = emptyList()
        navigator.leaveAdding()
    }
    // A stop asked for from the route: straight to searching, and back to the route if the search is given up.
    LaunchedEffect(navigator.searchForStop) {
        if (navigator.searchForStop) {
            navigator.searchForStop = false
            model.openSearch()
        }
    }
    var wasSearching by remember { mutableStateOf(false) }
    LaunchedEffect(model.searching) {
        if (model.searching) {
            wasSearching = true
        } else if (wasSearching) {
            wasSearching = false
            val nothing = model.query.isEmpty() && model.category == null && model.selected == null &&
                !model.picking && !model.showingSaved
            if (navigator.addingStop && nothing) leaveAdding()
        }
    }
    BackHandler(adding && model.selected == null && model.results.isEmpty() && model.query.isEmpty()) { leaveAdding() }
    BackHandler(model.selected != null || model.results.isNotEmpty() || model.query.isNotEmpty() || model.showingSaved) {
        if (model.selected != null && model.results.isNotEmpty()) model.select(null) else model.clear()
    }

    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(ask) {
        if (ask == null || ask is Ask.Go) return@LaunchedEffect
        settings = false
        trips = false
        model.clear()
        if (ask == Ask.Search) {
            model.openSearch()
        } else if (ask is Ask.Find) {
            model.submit(ask.words, centre())
        } else {
            val near = withTimeoutOrNull(5_000) { snapshotFlow { location.lastLocation?.position }.filterNotNull().first() }
                ?.toPoint()
            near?.let(::goTo)
            model.nearby(Category.Fuel, near ?: centre())
        }
        onAsked()
    }

    val typing = WindowInsets.isImeVisible
    val density = LocalDensity.current
    var sheetHeight by remember { mutableIntStateOf(0) }
    // Results, or the search that will bring them, or the list asked for.
    val listing = model.query.isNotEmpty() || model.category != null || model.showingSaved
    val hasSheet = model.selected != null || listing || model.loading || model.message != null
    var tall by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(model.query, model.category, model.showingSaved) { tall = false }

    // Frame the results in the part of the map the list does not cover.
    var framed by remember { mutableStateOf<String?>(null) }
    // The sheet grows as the results come in, so the framing is done again whenever its height changes.
    LaunchedEffect(model.results.map { it.point }, sheetHeight) {
        if (model.results.isEmpty()) {
            framed = null
            return@LaunchedEffect
        }
        // Not around a place being looked at, nor into the strip left by a sheet pulled up.
        if (model.selected != null || tall) return@LaunchedEffect
        // More of the same search arriving late does not pull the map back from where the user has since taken it.
        val search = "${model.query}|${model.category}"
        if (search == framed && map.cameraMoveReason == CameraMoveReason.Gesture) return@LaunchedEffect
        follow = false
        // A sheet still changing height starts this over, so only its settled height is framed around. The camera that
        // follows the car also lets go a frame later, and would undo the move if it came first.
        delay(150)
        repeat(3) { withFrameNanos { } }
        framed = search
        // Places of a kind: the ones nearest to where the user was looking. A search by name goes to its best match.
        val ofAKind = model.category != null || readQuery(model.query) != null
        val from = centre()
        val shown = if (ofAKind) model.results.map { it.point }.sortedBy { distanceMetres(from, it) }.take(FRAMED)
        else listOf(model.results.first().point)
        map.level()
        map.animateCameraToBounds(
            BoundingBox(
                southwest = Position(shown.minOf { it.lon } - MARGIN, shown.minOf { it.lat } - MARGIN),
                northeast = Position(shown.maxOf { it.lon } + MARGIN, shown.maxOf { it.lat } + MARGIN),
            ),
            CameraFit(
                // Keep the pins clear of the list: below it in portrait, between the two columns in landscape.
                fitPadding = if (landscape) DpPadding(left = 420.dp, right = 440.dp)
                // The map's own insets already keep clear of the sheet.
                else DpPadding(left = 32.dp, top = 48.dp, right = 32.dp, bottom = 48.dp),
            ),
        )
    }
    // Driving off with the map left open: back to the driving screen, unless the map is being used for something.
    val moving = pace > MOVING
    val idle = follow && !hasSheet && !typing && !menu && !settings && !model.searching && !model.picking
    LaunchedEffect(asDriving, moving, idle) {
        if (asDriving && moving && idle) {
            delay(BACK_TO_DRIVING)
            onDrive()
        }
    }

    // Far out, traffic would be threads too thin to read, over more cells than are worth asking about.
    LaunchedEffect(map) {
        snapshotFlow { map.cameraPosition }.collect { camera ->
            seen = camera.center.toPoint().takeIf { camera.zoom >= 9 }
            onScreen = map.viewport?.takeIf { camera.zoom >= 9 }?.let { view ->
                // The four corners: turned or tilted, the screen is not a box on the ground.
                val (wide, high) = with(density) { mapSize.width.toDp() to mapSize.height.toDp() }
                val corners = listOf(
                    DpOffset(0.dp, 0.dp), DpOffset(wide, 0.dp), DpOffset(0.dp, high), DpOffset(wide, high),
                ).mapNotNull { view.positionFromScreenLocation(it)?.toPoint() }
                if (corners.size < 4) null else cellsIn(
                    corners.minOf { it.lat }, corners.minOf { it.lon }, corners.maxOf { it.lat }, corners.maxOf { it.lon },
                ).takeIf { it.size <= 190 }
            }.orEmpty()
        }
    }

    Box(Modifier.fillMaxSize().onSizeChanged { mapHeight = it.height; mapSize = it }) {
        MapUnder(
            viewportInsets = PaddingValues(
                top = 140.dp,
                // The panel is at the right in landscape.
                end = if (landscape) 420.dp else 0.dp,
                bottom = if (hasSheet && !landscape) with(density) { sheetHeight.toDp() } else 24.dp,
            ),
            overlay = { Credits() },
            interactions = MapInteractions {
                callbacks {
                    longClick {
                        onEvent { event ->
                            event.position?.let { model.dropPin(it.toPoint()) }
                            ClickResult.Consume
                        }
                    }
                    click {
                        onUnhandled { event ->
                            focus.clearFocus()
                            // With a place open, a tap beside it only closes it.
                            facts = if (model.selected != null) emptyList()
                            else map.tapped(event)?.let { (at, reach) -> factsAt(at, reach, Area(), traffic) }.orEmpty()
                            model.select(null)
                            ClickResult.Pass
                        }
                    }
                }
            },
            onPick = model::select,
            onDrag = { follow = false },
        )

        if (outlasting(follow) && asDriving) CarMarker(map, { shown.value }, false)

        // Search sits left and results right in landscape, so the two never stack on top of each other.
        Column(
            Modifier.widthIn(max = if (landscape) 400.dp else Dp.Unspecified).statusBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchBar(
                model.query, if (adding) R.string.search_stop else R.string.search_hint, model::openSearch,
                onWords = { model.submit(it, centre()) },
            ) {
                if (listing) {
                    IconButton(onClick = { model.clear() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear))
                    }
                } else if (adding) {
                    IconButton(onClick = { leaveAdding() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
                    }
                } else {
                    ProfileMenu(
                        navigator, model, menu, { menu = it },
                        onDrive = onDrive, onTrips = { trips = true }, onSettings = { settings = true },
                    )
                }
            }
            ConnectionNote()
            RoadFacts(facts, { facts = emptyList() })
            // The chips would only be in the way of what was searched for.
            if (model.query.isEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                val chipColors = FilterChipDefaults.elevatedFilterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                )
                ElevatedFilterChip(
                    shape = CircleShape,
                    selected = model.showingSaved,
                    onClick = { focus.clearFocus(); model.showSaved(here?.toPoint() ?: centre()) },
                    label = { Text(stringResource(R.string.category_saved)) },
                    leadingIcon = { ChipIcon(R.drawable.ic_saved) },
                    colors = chipColors,
                )
                Category.entries.filter { !it.truck || navigator.trucks.driving }.forEach { category ->
                    ElevatedFilterChip(
                    shape = CircleShape,
                        selected = model.category == category,
                        onClick = { focus.clearFocus(); model.nearby(category, centre()) },
                        label = { Text(stringResource(category.label)) },
                        leadingIcon = { ChipIcon(category.icon) },
                        colors = chipColors,
                    )
                }
            }
            // Under whatever the search has above it, so never over the chips.
            if (!asDriving) Compass(map, Modifier.align(Alignment.End))
        }

        val selected = model.selected
        val from = here?.toPoint()
        val pick = { place: Place -> model.choose(place); goTo(place.point) }
        val route = { place: Place ->
            if (adding) {
                navigator.addStop(place)
                model.clear()
                model.corridor = emptyList()
            } else {
                onRoute(place, from ?: centre())
            }
        }
        val action = when {
            !adding -> R.string.directions
            navigator.editing != null -> R.string.pick_this
            else -> R.string.add_stop
        }
        if (!model.picking) Column(
            Modifier.align(Alignment.BottomEnd).widthIn(max = if (landscape) 420.dp else Dp.Unspecified).fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            // Out of the way while the sheet is pulled up.
            if (!tall || !hasSheet) Column(
                Modifier.padding(end = 12.dp, bottom = 16.dp)
                    .then(if (hasSheet) Modifier else Modifier.navigationBarsPadding()),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FloatingActionButton(
                    onClick = {
                        if (location.permission !is LocationPermission.Granted) location.requestPermission()
                        follow = true
                        here?.let {
                            scope.launch { map.animateCamera(CameraUpdate(center = it, zoom = 16.0)) }
                        }
                    },
                    shape = MaterialTheme.shapes.large,
                ) { Icon(painterResource(R.drawable.ic_my_location), stringResource(R.string.my_location)) }
            }

            if (hasSheet) Sheet(
                Modifier.onSizeChanged { sheetHeight = it.height },
                WindowInsets.navigationBars,
                pull = if (landscape) null else SheetPull(
                    full = tall,
                    onFull = { tall = it },
                    // As the close button does: a place goes back to the list it came from.
                    onClose = {
                        tall = false
                        if (model.selected != null && model.results.isNotEmpty()) model.select(null) else model.clear()
                    },
                    small = 320.dp,
                    // Pulled up it reaches to just under the search field.
                    large = (with(density) { mapHeight.toDp() } - 190.dp).coerceAtLeast(320.dp),
                ),
            ) {
                // Beside the map in landscape there is nothing to pull: it has the height there is.
                val side = if (landscape) (with(density) { mapHeight.toDp() } - 100.dp).coerceAtLeast(150.dp) else Dp.Unspecified
                Column(Modifier.heightIn(max = side)) {
                    if (selected == null && listing) {
                        ResultsHeader(
                            when {
                                model.query.isNotEmpty() -> model.query
                                model.showingSaved -> stringResource(R.string.category_saved)
                                else -> model.category?.let { stringResource(it.label) }.orEmpty()
                            },
                            model,
                        ) { model.clear() }
                    }
                    if (model.loading) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                    model.message?.let { Text(stringResource(it), Modifier.padding(8.dp)) }
                    if (selected != null) {
                        // How long the drive there takes, as Google says beside the name.
                        val drive by produceState<Double?>(null, selected.point, adding) {
                            value = null
                            if (!adding) value = navigator.glanceSeconds(selected)
                        }
                        PlaceDetails(
                            selected,
                            from,
                            kept = model.saved.firstOrNull { it.sameSpot(selected) },
                            onSave = { model.save(selected, it) },
                            onRoute = { route(selected) },
                            action = action,
                            onClose = { if (model.results.isNotEmpty()) model.select(null) else model.clear() },
                            onStart = if (adding) null else {
                                { route(selected); navigator.startWhenPlanned() }
                            },
                            drive = drive,
                            score = if (reviewable(selected)) score(model.reviews.of(selected)) else null,
                            facts = { model.charging?.let { ChargingCard(it) } },
                            photo = { model.photo?.let { PlacePhoto(it, selected.name) } },
                            // One picture is enough, and the place's own is the better one.
                            about = { model.article?.let { AboutPlace(it, pictured = model.photo == null) } },
                            reviews = if (!reviewable(selected)) null else {
                                {
                                    val mine = model.reviews.own(selected)
                                    ReviewsSection(
                                        selected.name, model.reviews.of(selected), mine?.review, model.reviews.publishing,
                                        linked = model.reviews.linked,
                                        linkedName = model.reviews.linkedName,
                                        onPublish = { stars, opinion, nickname, link, done ->
                                            model.publishReview(selected, stars, opinion, nickname, link, done)
                                        },
                                        onDelete = { mine?.let(model::deleteReview) },
                                        onReport = model::reportReview,
                                    )
                                }
                            },
                            onReviews = { tall = true },
                        )
                    } else {
                        // Picking a stop: how far along the way says more than how far off.
                        val along = model.category != null && corridor.size > 1
                        // Nearby places are ordered by the distance they show, which is from the user.
                        val order = if (model.category != null && !along) ResultOrder.Distance else model.order
                        val places = shown(model.results, model.filters, order, from, LocalDateTime.now())
                        if (places.isEmpty() && model.results.isNotEmpty()) {
                            Text(stringResource(R.string.none_pass), Modifier.padding(8.dp))
                        }
                        ResultsList(
                            places, model.saved,
                            distance = { place ->
                                if (along) context.getString(R.string.in_distance, formatDistance(onLine(corridor, place.point).along))
                                else from?.let { formatDistance(distanceMetres(it, place.point)) }
                            },
                            action = action, onClick = pick, onRoute = route, onSave = model::save,
                            score = { if (reviewable(it)) score(model.reviews.of(it)) else null },
                            charging = { if (lookOf(it.kind) == PlaceLook.Charging) stationAt(model.stations, it.point) else null },
                        )
                    }
                }
            }
        }

        if (model.picking) {
            // The pin stands on the middle of the map, which is what will be chosen.
            Icon(
                painterResource(R.drawable.ic_pin), null,
                Modifier.align(Alignment.Center).size(48.dp).offset(y = (-24).dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Sheet(Modifier.align(Alignment.BottomCenter), handle = false) {
                Text(stringResource(R.string.pick_on_map), Modifier.padding(8.dp), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = model::stopPicking, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
                    Button(onClick = { model.dropPin(underPin()) }, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.pick_this))
                    }
                }
            }
        }
    }
    if (model.searching) {
        BackHandler { model.closeSearch() }
        SearchPage(
            model, near = centre(), from = here?.toPoint(),
            hint = if (adding) R.string.search_stop else R.string.search_hint,
        ) { place ->
            keyboard?.hide()
            model.closeSearch()
            model.clear()
            model.choose(place)
            if (adding) {
                // Picked, and straight back to the route.
                model.clear()
                model.corridor = emptyList()
                navigator.addStop(place)
            } else {
                goTo(place.point)
            }
        }
    }
    BackHandler(model.picking) { model.stopPicking() }
    if (settings) SettingsScreen(navigator, model) { settings = false }
    if (trips) TripsScreen(navigator.trips, style) { trips = false }
}

@Composable
private fun ChipIcon(icon: Int) = Icon(painterResource(icon), null, Modifier.size(FilterChipDefaults.IconSize))
