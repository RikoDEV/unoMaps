package pl.unomaps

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.painterResource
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
    var cards by remember { mutableStateOf(Rect.Zero) }
    var facts by remember { mutableStateOf(emptyList<RoadFact>()) }
    val map = onSharedMap("drive") {
        if (!following) CarLayer({ pose.value }, inPictureInPicture)
        TrafficLayers(traffic)
        ReportLayers(navigator.watcher.area)
    }
    val shown = rememberGlide(map, here?.lat, here?.lon, here?.bearing, following, inPictureInPicture, mapHeight, landscape, shown = pose)
    DisposableEffect(navigator.keepScreenOn) {
        view.keepScreenOn = navigator.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    BackHandler { navigator.stopCruise() }
    // Words searched for, or a spot to choose on the map, are shown by the map screen: the drive ends for them.
    var searched by remember { mutableStateOf(false) }
    LaunchedEffect(model.searching) {
        if (model.searching) {
            searched = true
        } else if (searched) {
            searched = false
            if (model.query.isNotEmpty() || model.picking) navigator.stopCruise()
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
            overlay = { if (!inPictureInPicture) Credits(corner = true) },
            // A drag hands the map to the user; the re-centre button gives it back. On the map itself, not the whole
            // screen, so that a swipe on a card over it is not taken for one.
            interactions = MapInteractions {
                callbacks {
                    click {
                        onUnhandled { event ->
                            facts = map.tapped(event)?.let { (at, reach) -> factsAt(at, reach, navigator.watcher.area, traffic) }.orEmpty()
                            ClickResult.Pass
                        }
                    }
                }
            },
            onDrag = { following = false },
        )
        if (following) CarMarker(map, { shown.value }, inPictureInPicture)

        // Only where a route has just ended while in the small window.
        if (inPictureInPicture) {
            SmallPanel(navigator, Modifier.align(Alignment.BottomCenter))
            return@Box
        }
        if (following) ComingMark(map, navigator.watcher, { shown.value }, cards, onLook = look)

        Column(
            Modifier.align(Alignment.TopStart).statusBarsPadding().padding(6.dp).widthIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // As far in from the edges as on the map screen.
            Box(Modifier.padding(6.dp)) {
                SearchBar("", R.string.search_hint, onClick = {
                    // Nothing left over from before the drive is mistaken for what is searched for now.
                    model.clear()
                    model.openSearch()
                }, onWords = {
                    model.submit(it, here?.let { at -> Point(at.lat, at.lon) } ?: start)
                    // What was found is shown by the map screen.
                    navigator.stopCruise()
                }) {
                    ProfileMenu(
                        navigator, model, menu, { menu = it },
                        onDrive = null, onTrips = { trips = true }, onSettings = { settings = true },
                    )
                }
            }
            DriveCards(navigator.watcher, Modifier.onGloballyPositioned { cards = it.boundsInRoot() }, onLook = look) {
                    SpeedPill(
                        navigator.speed, navigator.limit, navigator.colour, navigator.watcher.far,
                        navigator.overtakingBanned, look, onWrongLimit = navigator.watcher::wrongLimit
                    )
                }
            RoadFacts(facts, { facts = emptyList() })
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // The question takes the buttons' place for the few seconds it is up.
            AskCard(navigator.watcher)
            // Re-centre beside the buttons, not under them: appearing, it must not move what a thumb is reaching for.
            Box(Modifier.fillMaxWidth()) {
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
            Notice(navigator.watcher)
            // The road's name in the middle of the screen, whatever stands beside it.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    RoadName(
                        navigator.roadName?.takeIf { !navigator.vague } ?: stringResource(
                            when {
                                !rememberLocationOn() -> R.string.location_off
                                navigator.vague -> R.string.gps_vague
                                here == null -> R.string.waiting_for_gps
                                else -> R.string.drive_mode
                            },
                        ),
                    )
                }
            }
        }
    }
    if (model.searching && !inPictureInPicture) {
        BackHandler { model.closeSearch() }
        val car = here?.let { Point(it.lat, it.lon) }
        SearchPage(model, near = car ?: start, from = car, hint = R.string.search_hint) { place ->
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
