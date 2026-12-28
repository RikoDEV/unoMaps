package pl.unomaps

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.util.Log
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.CarToast
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.model.Action
import androidx.car.app.model.Alert
import androidx.car.app.model.CarText
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Trip
import androidx.car.app.validation.HostValidator
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import uniffi.ferrostar.TripState

/** What Android Auto talks to. */
class CarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        // A debug build takes any host, such as the desktop head unit; a released one only Google's.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(sessionInfo: SessionInfo): Session =
        if (sessionInfo.displayType == SessionInfo.DISPLAY_TYPE_CLUSTER) ClusterSession() else CarSession()
}

/** A `geo:` address as the place it names: a point, or words to search for. */
fun geoRequest(address: String): Pair<Point?, String?> {
    // The assistant writes spaces as pluses.
    val rest = address.removePrefix("geo:").replace('+', ' ')
    val query = rest.substringAfter("q=", "").substringBefore('&')
    fun point(text: String): Point? {
        val (lat, lon) = text.substringBefore('(').split(',').takeIf { it.size >= 2 } ?: return null
        val at = Point(lat.trim().toDoubleOrNull() ?: return null, lon.trim().toDoubleOrNull() ?: return null)
        // "0,0" is how an address without coordinates is written.
        return at.takeIf { (it.lat != 0.0 || it.lon != 0.0) && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
    }
    return (point(query) ?: point(rest.substringBefore('?'))) to query.takeIf { it.isNotBlank() && point(it) == null }
}

private class CarSession : Session(), DefaultLifecycleObserver {
    private val view = CarView()
    private var map: CarMap? = null
    private lateinit var drive: CarDrive
    private var guiding = false

    private val navigator get() = drive.navigator

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val navigator = (carContext.applicationContext as App).navigator
        drive = CarDrive(navigator, view)
        navigator.inCar = true
        // Already up over another app: the car's own screen takes over from it.
        navigator.bubble.hide()
        view.night = carContext.isDarkMode
        navigator.dark = view.night
        val surface = CarMap(carContext, navigator, view)
        map = surface
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface)
        val screen = DriveScreen(carContext, drive)
        view.pick = { screen.goTo(drive, it) }
        watch(screen)
        handle(intent)
        return screen
    }

    private fun watch(root: DriveScreen) {
        val manager = carContext.getCarService(NavigationManager::class.java)
        manager.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                navigator.cancel()
            }

            override fun onAutoDriveEnabled() {
                drive.autoDrive = true
            }
        })
        // None until this session's first screen has been taken by the car.
        val screens = carContext.getCarService(androidx.car.app.ScreenManager::class.java)
        fun top() = if (screens.stackSize > 0) screens.top else null

        // Whatever the templates show: when it changes, ask for them again.
        lifecycleScope.launch {
            snapshotFlow {
                listOf(
                    navigator.state.tripState, navigator.driving, navigator.turn, navigator.routes, navigator.chosen,
                    navigator.loading, navigator.failed, navigator.watcher.warning?.spot?.id, navigator.sound,
                    navigator.rerouting,
                )
            }.distinctUntilChanged().collect {
                top()?.invalidate()
                if (top() !== root) root.invalidate()
                guide(manager)
            }
        }
        // With nowhere to go, the car's screen is the driving mode: it follows and warns.
        lifecycleScope.launch {
            snapshotFlow { navigator.destination == null && !navigator.driving && !navigator.cruising }.collect { idle ->
                if (idle && carContext.located()) navigator.startCruise()
                root.invalidate()
            }
        }
        if (!carContext.asks()) lifecycleScope.launch {
            var asking: AskScreen? = null
            // The panel takes the place of the turn banner, so it gives way where there is a turn to make.
            snapshotFlow { navigator.watcher.ask.takeUnless { navigator.turnClose() } }.collect { spot ->
                asking?.let(screens::remove)
                asking = null
                // Not over something the driver is in the middle of.
                if (spot != null && top() === root) asking = AskScreen(carContext, navigator.watcher, spot).also(screens::push)
            }
        }
        lifecycleScope.launch {
            var shown: Int? = null
            snapshotFlow { navigator.watcher.ask }.collect { spot ->
                if (!carContext.asks()) return@collect
                val app = carContext.getCarService(AppManager::class.java)
                shown?.let(app::dismissAlert)
                shown = spot?.id?.hashCode()
                if (spot == null) return@collect
                fun answer(label: Int, there: Boolean) = Action.Builder().setTitle(carContext.getString(label))
                    .setOnClickListener { navigator.watcher.answer(there) }.build()
                app.showAlert(
                    Alert.Builder(spot.id.hashCode(), carContext.askTitle(), ASK_MS)
                        .setSubtitle(CarText.create(spotNameAndSource(carContext, spot)))
                        .addAction(answer(R.string.there_yes, true))
                        .addAction(answer(R.string.there_gone, false))
                        .build(),
                )
            }
        }
    }

    /** Tells the car of the drive, for its instrument cluster and for it to silence other navigation. */
    private fun guide(manager: NavigationManager) {
        try {
            if (navigator.driving != guiding) {
                guiding = navigator.driving
                if (guiding) manager.navigationStarted() else manager.navigationEnded()
            }
            if (!guiding) return
            val trip = navigator.state.tripState as? TripState.Navigating ?: return
            val name = navigator.destination?.name ?: return
            val told = Trip.Builder().addDestination(
                Destination.Builder().setName(name).build(),
                estimate(
                    trip.progress.distanceRemaining, trip.progress.durationRemaining + navigator.routeWatch.delayAhead,
                ),
            )
            if (navigator.rerouting) {
                told.setLoading(true)
            } else {
                val step = carStep(carContext, navigator) ?: return
                told.addStep(step, estimate(trip.progress.distanceToNextManeuver, trip.progress.durationToNextManeuver()))
                navigator.roadName?.let(told::setCurrentRoad)
            }
            manager.updateTrip(told.build())
        } catch (refused: IllegalStateException) {
            Log.w("unoMaps", "the car would not take the trip", refused)
        }
    }

    private fun toast(text: String) = CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()

    /** Something asked of the app aloud, other than where to go. */
    private fun perform(act: Map<String, String>) {
        val screens = carContext.getCarService(androidx.car.app.ScreenManager::class.java)
        lifecycleScope.launch {
            while (screens.stackSize == 0) delay(10)
            when (val left = navigator.spoken(carContext, act)) {
                Spoken.Done -> Unit
                Spoken.Back -> if (screens.stackSize > 1) screens.pop()
                Spoken.Follow -> {
                    screens.popToRoot()
                    view.recentre()
                }
                is Spoken.Words -> toast(left.text)
                is Spoken.Which -> {
                    screens.popToRoot()
                    screens.push(
                        VariantsScreen(carContext, left.report.group) { kind, _, brand ->
                            navigator.watcher.report(kind, left.at, left.report.otherSide, brand)
                            screens.popToRoot()
                        },
                    )
                }
            }
        }
    }

    /** "Navigate to…" said to the car, or sent from another app; or a place looked for, or another thing asked. */
    private fun handle(intent: Intent) {
        val data = intent.data ?: return
        spokenAct(data.toString())?.let { return perform(it) }
        if (data.scheme != "geo") return
        val looking = intent.action == Intent.ACTION_VIEW
        if (!looking && intent.action != CarContext.ACTION_NAVIGATE) return
        val (point, words) = geoRequest(data.schemeSpecificPart?.let { "geo:$it" } ?: return)
        val asStop = "intent=add_a_stop" in data.schemeSpecificPart
        val screens = carContext.getCarService(androidx.car.app.ScreenManager::class.java)
        lifecycleScope.launch {
            // At the start of a session this comes before the first screen is up; the routes go on top of it.
            while (screens.stackSize == 0) delay(10)
            if (looking && point == null) {
                screens.popToRoot()
                screens.push(SearchScreen(carContext, drive, words ?: return@launch))
                return@launch
            }
            try {
                val place = point?.let { Place(words ?: carContext.getString(R.string.dropped_pin), "", it) }
                    ?: words?.let { PlaceApi.search(it, navigator.here?.let { at -> Point(at.lat, at.lon) } ?: Point(52.23, 21.01)) }
                        ?.firstOrNull()
                    ?: return@launch toast(carContext.getString(R.string.no_places))
                if (asStop && navigator.driving) return@launch navigator.addStop(place)
                navigator.plan(place, null)
                screens.popToRoot()
                screens.push(PreviewScreen(carContext, drive))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "could not go there", failed)
                toast(carContext.getString(R.string.server_unreachable))
            }
        }
    }

    override fun onNewIntent(intent: Intent) = handle(intent)

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        // Remembered, not re-read later: the answer can be stale while the car rebuilds its screen.
        view.night = carContext.isDarkMode
        navigator.dark = view.night
    }

    override fun onDestroy(owner: LifecycleOwner) {
        if (!::drive.isInitialized) return
        map?.release()
        map = null
        navigator.inCar = false
        // A route being driven goes on, on the phone.
        navigator.stopCruise()
    }
}

fun uniffi.ferrostar.TripProgress.durationToNextManeuver(): Double =
    if (distanceRemaining <= 0) 0.0 else durationRemaining * (distanceToNextManeuver / distanceRemaining).coerceIn(0.0, 1.0)
