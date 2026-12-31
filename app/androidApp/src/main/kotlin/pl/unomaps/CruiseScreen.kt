package pl.unomaps

import org.maplibre.compose.camera.CameraUpdate
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.LaunchedEffect
import android.content.res.Configuration
import kotlinx.coroutines.delay
import android.location.LocationManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import uniffi.unomaps_core.Spot

/**
 * Driving mode: the map following the car, the speed against the limit of this road, and warnings. No route, until a
 * place is searched for.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CruiseScreen(navigator: Navigator, model: MapViewModel, dark: Boolean, inPictureInPicture: Boolean, start: Point) {
    val context = LocalContext.current
    val view = LocalView.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val style = rememberStyle(dark, navigator.look, navigator.buildings, marked = true)
    var following by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var trips by rememberSaveable { mutableStateOf(false) }
    var mapHeight by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val here = navigator.here
    val traffic = rememberTraffic(navigator.watcher.community, navigator.showTraffic) {
        listOfNotNull(navigator.here?.let { Point(it.lat, it.lon) })
    }

    val pose = remember { mutableStateOf<Pose?>(null) }
    var pill by remember { mutableStateOf(Rect.Zero) }
    var cards by remember { mutableStateOf(Rect.Zero) }
    var strip by remember { mutableStateOf(Rect.Zero) }
    var facts by remember { mutableStateOf(emptyList<RoadFact>()) }
    WarningCloses(navigator.watcher) { facts = emptyList() }
    val map = onSharedMap("drive") {
        if (!following) CarLayer({ pose.value }, inPictureInPicture)
        TrafficLayers(traffic)
        ReportLayers(navigator.watcher.area)
    }
    var zoom by rememberSaveable { mutableDoubleStateOf(0.0) }
    val zoomBy: (Double) -> Unit = { by ->
        if (following) zoom = drivingZoom(zoom, by)
        else scope.launch { map.animateCamera(CameraUpdate(zoom = map.cameraPosition.zoom + by)) }
    }
    val shown = rememberGlide(
        map, here?.lat, here?.lon, here?.bearing, (navigator.speed ?: 0) / 3.6, following, inPictureInPicture, mapHeight, landscape,
        zoom = if (inPictureInPicture) 0.0 else zoom, shown = pose, held = mapHeld(),
    )
    DisposableEffect(navigator.keepScreenOn) {
        view.keepScreenOn = navigator.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    BackHandler { navigator.stopCruise() }
    // What was searched for, or a spot to choose on the map, is shown by the map screen: the drive ends for them.
    var searched by remember { mutableStateOf(false) }
    LaunchedEffect(model.searching) {
        if (model.searching) {
            searched = true
        } else if (searched) {
            searched = false
            if (model.query.isNotEmpty() || model.category != null || model.showingSaved || model.picking) navigator.stopCruise()
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val look: (Spot) -> Unit = {
        following = false
        scope.launch { map.lookAt(it) }
    }

    Box(Modifier.fillMaxSize().onSizeChanged { mapHeight = it.height }) {
        MapUnder(
            viewportInsets = PaddingValues(bottom = if (inPictureInPicture) SmallPanelHeight else 76.dp),
            overlay = { if (!inPictureInPicture) Credits(corner = true, inLine = true) },
            // A drag hands the map to the user; the re-centre button gives it back. On the map itself, not the whole
            // screen, so that a swipe on a card over it is not taken for one.
            interactions = MapInteractions {
                callbacks {
                    click {
                        onUnhandled { event ->
                            facts = map.tapped(event)?.let { (at, reach) ->
                                factsAt(at, reach, navigator.watcher.area, traffic, warned = navigator.watcher.warning?.spot)
                            }.orEmpty()
                            ClickResult.Pass
                        }
                    }
                }
            },
            onDrag = { following = false },
        )
        if (outlasting(following)) CarMarker(map, { shown.value }, inPictureInPicture)

        // Only where a route has just ended while in the small window.
        if (inPictureInPicture) {
            SmallPanel(navigator, Modifier.align(Alignment.BottomCenter))
            return@Box
        }
        if (following) ComingMark(
            // The map is seen beside a card, but not through the buttons on the first line.
            map, navigator.watcher, { shown.value }, if (cards.isEmpty) pill else Rect(pill.left, pill.top, maxOf(pill.right, cards.right), cards.bottom),
            top = strip.bottom, seenFrom = 0f, covers = listOf(pill, cards, strip), onLook = look,
        )

        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(12.dp),
        ) {
            // The speed stays here whatever comes up under it: a driver finds it without looking for it.
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    Box(Modifier.onGloballyPositioned { pill = it.boundsInRoot() }) {
                        SpeedPill(navigator, look, navigator.watcher::wrongLimit)
                    }
                }
                SearchStrip(false, "", R.string.search_hint, onSearch = {
                    // Nothing left over from before the drive is mistaken for what is searched for now.
                    model.clear()
                    model.openSearch()
                }, onWords = {
                    model.submit(it, here?.let { at -> Point(at.lat, at.lon) } ?: start)
                    // What was found is shown by the map screen.
                    navigator.stopCruise()
                }, modifier = Modifier.onGloballyPositioned { strip = it.boundsInRoot() }) {
                    MainMenu(
                        navigator, model, menu, { menu = it },
                        onDrive = null, onTrips = { trips = true }, onSettings = { settings = true },
                    )
                }
            }
            DriveCards(navigator.watcher, Modifier.onGloballyPositioned { cards = it.boundsInRoot() }, onLook = look)
            RoadFacts(facts, { facts = emptyList() })
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AskCard(navigator.watcher)
            if (!following) RecentreButton { following = true; zoom = 0.0 }
            Notice(navigator.watcher)
            DriveLine(
                navigator,
                // As in navigation, the road's name or number; a road that goes by none leaves the place empty. Only
                // what keeps the car from being found is said instead.
                when {
                    !rememberLocationOn() -> stringResource(R.string.location_off)
                    navigator.vague -> stringResource(R.string.gps_vague)
                    here == null -> stringResource(R.string.waiting_for_gps)
                    else -> navigator.roadName
                },
                onZoom = zoomBy,
            )
        }
    }
    if (model.searching && !inPictureInPicture) {
        BackHandler { model.closeSearch() }
        val car = here?.let { Point(it.lat, it.lon) }
        SearchPage(
            model, near = car ?: start, from = car, hint = R.string.search_hint, truck = navigator.trucks.driving,
            onNearby = { model.shortcut(it, car ?: start) },
        ) { place ->
            keyboard?.hide()
            model.closeSearch()
            model.choose(place)
            model.clear()
            // Straight to the way there: a driver is not made to read about the place first.
            navigator.plan(place, car)
        }
    }
    if (settings) SettingsScreen(navigator, model) { settings = false }
    if (trips) TripsScreen(navigator.trips, style) { trips = false }
}

/** Whether location is turned on in Android. Looked at now and then, as the switch is a swipe away on any screen. */
@Composable
private fun rememberLocationOn(): Boolean {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(LocationManager::class.java) }
    var on by remember { mutableStateOf(manager.isLocationEnabled) }
    LaunchedEffect(Unit) {
        while (true) {
            on = manager.isLocationEnabled
            delay(2_000)
        }
    }
    return on
}
