package pl.unomaps

import uniffi.unomaps_core.TruckCheck
import android.annotation.SuppressLint
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import androidx.core.content.ContextCompat
import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Named
import uniffi.unomaps_core.Probes
import uniffi.unomaps_core.Through
import uniffi.ferrostar.SpokenInstruction
import uniffi.ferrostar.RouteRequest
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.categoryOf
import org.json.JSONException
import org.json.JSONObject
import com.stadiamaps.ferrostar.core.http.IResponse
import com.stadiamaps.ferrostar.core.http.HttpClientProvider
import com.stadiamaps.ferrostar.core.SpokenInstructionObserver
import android.os.Vibrator
import android.os.VibrationEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.stadiamaps.ferrostar.core.FerrostarCore
import com.stadiamaps.ferrostar.core.NavigationState
import com.stadiamaps.ferrostar.core.http.OkHttpClientProvider.Companion.toOkHttpClientProvider
import com.stadiamaps.ferrostar.core.location.NavigationLocationProvider
import com.stadiamaps.ferrostar.core.location.SimulatedLocationProvider
import com.stadiamaps.ferrostar.core.location.toUserLocation
import com.stadiamaps.ferrostar.core.service.FerrostarForegroundServiceManager
import java.io.IOException
import java.time.Duration
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import uniffi.ferrostar.CourseFiltering
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.NavigationControllerConfig
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteDeviationTracking
import uniffi.ferrostar.TripState
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint
import uniffi.ferrostar.WaypointAdvanceMode
import uniffi.ferrostar.WaypointKind
import uniffi.ferrostar.WellKnownRouteProvider
import uniffi.ferrostar.stepAdvanceDistanceEntryAndSnappedExit
import uniffi.ferrostar.stepAdvanceDistanceToEndOfStep

/** As many stops as a drive can have before its destination. */
const val MAX_STOPS = 5

/** Jams that add this much are worth looking for a way round. */
private const val JAMMED_SECONDS = 120

class Navigator(private val app: Application) {
    private val scope = MainScope()
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val device = Positions(app)
    private val simulator = SimulatedLocationProvider()
    private val locations = NavigationLocationProvider(device, simulator)
    private val exitWords
        get() = ExitWords(
            app.resources.getStringArray(R.array.router_ordinals).asList(),
            app.getString(R.string.router_exit_phrase), app.getString(R.string.router_then),
        )
    private val engine = Voice(app).apply { settings = WarningSettings.fromJson(prefs.getString("warnings", null)) }

    /** Speaks as the library asks, adding which lanes to take, which its sentences leave out. */
    private val voice: SpokenInstructionObserver = object : SpokenInstructionObserver by engine {
        override fun onSpokenInstructionTrigger(spokenInstruction: SpokenInstruction) =
            engine.onSpokenInstructionTrigger(withLanes(spokenInstruction))
    }

    var warnings by mutableStateOf(engine.settings)
        private set

    /** Lanes and direction signs, read from the route answers before the library drops them. */
    @Volatile private var turns: List<Turn> = emptyList()

    /** The latest route was made on the phone, and nobody could be asked about traffic on it. */
    var routedByPhone by mutableStateOf(false)
        private set

    /** Unpaved roads were to be avoided, and the latest route could not be made without them. */
    var unpavedAnyway by mutableStateOf(false)
        private set

    private val network by lazy {
        OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build().toOkHttpClientProvider()
    }
    private val http = object : HttpClientProvider {
        private suspend fun ask(
            asked: RouteRequest.HttpPost, sent: String, server: Boolean, byPhone: (Boolean) -> Unit,
        ): Pair<IResponse, ByteArray?> {
            var direct: IResponse? = null
            val body = try {
                Backend.ask("/v1/route", sent, byPhone = byPhone, server = server) {
                    val answer = network.call(asked.copy(body = sent.toByteArray()))
                    direct = answer
                    answer.bodyBytes()?.decodeToString().orEmpty()
                }.toByteArray()
            } catch (unreachable: IOException) {
                null
            }
            val response = direct ?: object : IResponse {
                override val isSuccessful = body != null
                override val code = if (body != null) 200 else 502
                override fun bodyBytes() = body
            }
            return response to body
        }

        override suspend fun call(request: RouteRequest): IResponse {
            val asked = request as RouteRequest.HttpPost
            var sent = leavingAt(asked.body.decodeToString(), LocalDateTime.now())
                .let { if (trucks.driving) keepOffRestricted(it) else it }
            var phone = false
            var server = false
            var (response, body) = ask(asked, sent, server) { phone = it }
            var lifted = false
            // Some places cannot be reached on paved roads alone: better a route that says so than none.
            if (!response.isSuccessful) withUnpaved(sent)?.let { eased ->
                val (next, found) = ask(asked, eased, server) { phone = it }
                if (next.isSuccessful && found != null) {
                    response = next
                    body = found
                    sent = eased
                    lifted = true
                }
            }
            var blind = false
            if (phone) {
                val jams = body?.let { jams(it.decodeToString()) }
                blind = jams == null
                // The phone knows no traffic: a way round a jam is the server's to find.
                if (jams != null && jams >= JAMMED_SECONDS) {
                    val (next, around) = ask(asked, sent, server = true) { phone = it }
                    if (next.isSuccessful && around != null) {
                        response = next
                        body = around
                        server = true
                    }
                }
            }
            // A truck's route that drives into a mapped limit is asked for again, keeping away from the spot.
            // So is any route through a road that drivers or the roads authority say is closed.
            run {
                val away = LinkedHashSet<Geo>()
                for (round in 1..AROUND_ROUNDS) {
                    val answer = body?.takeIf { response.isSuccessful }?.decodeToString() ?: break
                    val found = try {
                        (if (trucks.driving) trucks.blocked(answer) else emptyList()) + closed(answer)
                    } catch (broken: JSONException) {
                        Log.w("unoMaps", "cannot check this route", broken)
                        break
                    }
                    if (!away.addAll(found) || away.size > 30) break
                    val again = keepingAway(sent, away)
                    val (next, without) = ask(asked, again, server) { phone = it }
                    // No way around: keep what there was, and the summary says what it crosses.
                    if (!next.isSuccessful || without == null) break
                    response = next
                    body = without
                }
            }
            routedByPhone = phone && blind
            unpavedAnyway = lifted
            if (response.isSuccessful) body = body?.let { found ->
                countExits(found.decodeToString(), exitWords) { question ->
                    Backend.ask("/v1/match", question, server = server, soon = true) {
                        http("${BuildConfig.VALHALLA_URL}/trace_attributes", question, 5_000)
                    }
                }.toByteArray()
            }
            if (response.isSuccessful && body != null) {
                try {
                    // Newest first; the cap keeps a day of re-routing from piling up.
                    turns = (parseTurns(body.decodeToString()) + turns).take(2_000)
                } catch (broken: JSONException) {
                    Log.w("unoMaps", "no lane data in this answer", broken)
                }
            }
            return object : IResponse {
                override val isSuccessful = response.isSuccessful
                override val code = response.code
                override fun bodyBytes() = body
            }
        }
    }
    /** Seconds the jams on the first route of an answer add to it; null if they cannot be told. */
    private suspend fun jams(answer: String): Double? = try {
        val first = JSONObject(answer).getJSONArray("routes").getJSONObject(0)
        withTimeoutOrNull(5_000) {
            routeWatch.jams(decodePolyline(first.getString("geometry")), first.getDouble("distance"), first.getDouble("duration"))
        }
    } catch (broken: JSONException) {
        Log.w("unoMaps", "cannot check this route for jams", broken)
        null
    }

    private suspend fun closed(answer: String): List<Geo> {
        val answered = JSONObject(answer).optJSONArray("routes") ?: return emptyList()
        return (0 until answered.length()).flatMap { i ->
            routeWatch.closedOn(decodePolyline(answered.getJSONObject(i).getString("geometry")))
        }.map { Geo(it.lat, it.lon) }
    }

    private val service = FerrostarForegroundServiceManager(app, TripNotice(app, ::journey))

    private val tripProgress = TripProgress()
    /** Where the stops lie along the route they were worked out for. */
    private var stopsAlong: Triple<Any, List<Place>, List<Double>>? = null

    /** How the drive stands, for the notification; null without a route. */
    private fun journey(trip: TripState.Navigating): Journey? {
        val route = built?.state?.value?.routeGeometry?.takeIf { it.size > 1 } ?: return null
        fun line() = route.map { Point(it.lat, it.lng) }
        val (gone, total) = tripProgress.update(route, trip.progress.distanceRemaining) {
            line().zipWithNext(::distanceMetres).sum()
        }
        val passed = stops
        val along = stopsAlong?.takeIf { it.first === route && it.second === passed }?.third
            ?: line().let { points -> passed.map { onLine(points, it.point).along } }
                .also { stopsAlong = Triple(route, passed, it) }
        val toll = ahead.next.firstOrNull { it.kind == AheadKind.Toll }?.far
        fun whole(along: Double) = (tripProgress.before + along).roundToInt()
        val seen = routeWatch.drive
        val done = routeWatch.driveLength - trip.progress.distanceRemaining
        val trouble = seen.found.filter { obstacleGroup(it.heard.kind) in Stoppers }
        return Journey(
            gone.roundToInt(), total.roundToInt(), along.map { (tripProgress.before + it).roundToInt() },
            toll?.let { (gone + it).roundToInt() }, settings.vehicle,
            jams = seen.jams.map { whole(it.from)..whole(it.to) },
            trouble = trouble.map { whole(it.along) },
            delay = routeWatch.delayAhead.roundToInt(),
            next = trouble.firstOrNull { it.along > done + 30 }?.let {
                app.getString(
                    R.string.in_distance_of, app.getString(kindLabel(it.heard.kind)), formatDistance(it.along - done),
                )
            },
        )
    }

    var avoidTolls by mutableStateOf(prefs.getBoolean("avoidTolls", false))
        private set
    var avoidMotorways by mutableStateOf(prefs.getBoolean("avoidMotorways", false))
        private set

    var avoidFerries by mutableStateOf(prefs.getBoolean("avoidFerries", false))
        private set
    var avoidUnpaved by mutableStateOf(prefs.getBoolean("avoidUnpaved", false))
        private set

    val trucks = Trucks(app) { settings.vehicle == Vehicle.Truck }

    /** The mapped limits on the chosen route; null while unknown. */
    var truckCheck by mutableStateOf<TruckCheck?>(null)
        private set
    private var truckJob: Job? = null

    /** Another vehicle, or other figures: a route planned for the old one is no good. */
    fun vehicleChanged() {
        if (destination != null && !driving) planAgain()
        watcher.configure()
    }

    private fun checkTruck() {
        truckJob?.cancel()
        truckCheck = null
        val line = preview?.geometry?.map { Geo(it.lat, it.lng) } ?: return
        if (trucks.current != null) truckJob = scope.launch { truckCheck = trucks.check(line) }
    }

    /** The library fixes the routing options when it is built, so a change means building it again. */
    private var built: FerrostarCore? = null
    private var core: FerrostarCore
        get() = built ?: newCore().also { built = it }
        set(value) {
            built = value
        }

    private fun newCore() = FerrostarCore(
        wellKnownRouteProvider = WellKnownRouteProvider.Valhalla(
            "${BuildConfig.VALHALLA_URL}/route",
            // Never a car's route for a truck.
            if (trucks.driving) "truck" else "auto",
            routeOptions(
                app.getString(R.string.router_language), avoidTolls, avoidMotorways, avoidFerries, avoidUnpaved, trucks.current?.costing(),
            ),
        ),
        httpClient = http,
        locationProvider = locations,
        navigationControllerConfig = NavigationControllerConfig(
            WaypointAdvanceMode.WaypointWithinRange(100.0),
            stepAdvanceDistanceEntryAndSnappedExit(30u, 5u, 32u),
            stepAdvanceDistanceToEndOfStep(10u, 32u),
            RouteDeviationTracking.StaticThreshold(25u, 50.0),
            CourseFiltering.SNAP_TO_ROUTE,
        ),
        foregroundServiceManager = service,
    )

    /** Null until a destination is chosen. */
    var destination by mutableStateOf<Place?>(null)
        private set

    /** Places to pass on the way there, in order. */
    var stops by mutableStateOf<List<Place>>(emptyList())
        private set

    /** The map is up to pick another stop; the route and any drive stay as they are meanwhile. */
    var addingStop by mutableStateOf(false)

    /** Set with `addingStop` where the search is to open at once. */
    var searchForStop by mutableStateOf(false)

    /** Which place on the way the one picked is to replace; null to add one. */
    var editing by mutableStateOf<Int?>(null)
        private set

    /** The drive is to begin as soon as there is a route: asked for from a place, without a look at the routes. */
    var startAsked by mutableStateOf(false)
        private set

    /** While a changed list of stops is being routed, the drive still follows the old one. */
    private var changing by mutableStateOf(false)
    /** Between routes: what is known of the next turn no longer holds. */
    val rerouting: Boolean get() = state.isCalculatingNewRoute || changing

    /** The routes offered before the drive starts, best first. */
    var routes by mutableStateOf<List<Route>>(emptyList())
        private set
    var chosen by mutableStateOf(0)
        private set
    val preview: Route? get() = routes.getOrNull(chosen)

    /** Other ways from here, offered during a drive; null while not asked for. */
    var others by mutableStateOf<List<Route>?>(null)
        private set

    /** A drive that was still going when the app was last closed by the system. */
    var interrupted by mutableStateOf(loadInterrupted())
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf<Int?>(null)
        private set
    var state by mutableStateOf(NavigationState())
        private set
    var driving by mutableStateOf(false)
        private set
    var simulating by mutableStateOf(false)
        private set
    var sound by mutableStateOf(SoundMode.entries.firstOrNull { it.name == prefs.getString("sound", null) } ?: SoundMode.All)
        private set
    val muted get() = sound == SoundMode.Muted
    var settings by mutableStateOf(SpeedSettings.fromJson(prefs.getString("speed", null)))
        private set
    var speed by mutableStateOf<Int?>(null)
        private set
    var limit by mutableStateOf<Limit?>(null)
        private set
    var overtakingBanned by mutableStateOf(false)
        private set

    /** The app's theme as last drawn, for what is drawn outside it. */
    var dark by mutableStateOf(false)
    var colour by mutableStateOf(SpeedColour.Normal)
        private set

    /** The next manoeuvre, with the lanes and sign the map has for it. */
    var turn by mutableStateOf<Turn?>(null)
        private set

    /** What kind of road each piece of the route is, and where its traffic lights stand. */
    var roads by mutableStateOf<List<Stretch>>(emptyList())
        private set
    /** Driving mode: warnings with no route. */
    /** Open straight into driving mode: the driver should not have to ask every time. */
    var autoDrive by mutableStateOf(prefs.getBoolean("autoDrive", true))
        private set

    fun change(autoDrive: Boolean) {
        this.autoDrive = autoDrive
        prefs.edit().putBoolean("autoDrive", autoDrive).apply()
    }

    var keepScreenOn by mutableStateOf(prefs.getBoolean("screenOn", true))
        private set

    fun keepScreenOn(on: Boolean) {
        keepScreenOn = on
        prefs.edit().putBoolean("screenOn", on).apply()
    }

    /** Ends a drive left running in a car that has been standing for a quarter of an hour. */
    var stopWhenParked by mutableStateOf(prefs.getBoolean("stopParked", false))
        private set

    fun stopWhenParked(on: Boolean) {
        stopWhenParked = on
        standing.reset(SystemClock.elapsedRealtime())
        prefs.edit().putBoolean("stopParked", on).apply()
    }

    private val standing = Standing()

    private fun endIfParked() {
        if (!stopWhenParked || !standing.parked(SystemClock.elapsedRealtime())) return
        if (cruising) {
            stopCruise()
        } else if (driving && !simulating) {
            // Parked on the way, not arrived: the route is offered again when the driver is back.
            val to = destination ?: return
            val via = stops
            cancel()
            stops = via
            remember(to)
            stops = emptyList()
            interrupted = to
        }
    }

    var look by mutableStateOf(MapLook.entries.getOrElse(prefs.getInt("look", 0)) { MapLook.Standard })
        private set

    fun choose(look: MapLook) {
        this.look = look
        prefs.edit().putInt("look", look.ordinal).apply()
    }

    /** Coloured lines for how the roads are going. */
    var showTraffic by mutableStateOf(prefs.getBoolean("traffic", true))
        private set

    fun showTraffic(on: Boolean) {
        showTraffic = on
        prefs.edit().putBoolean("traffic", on).apply()
    }

    /** Giving one's own speed, in short anonymous pieces. On until the driver turns it off. */
    var sharing by mutableStateOf(prefs.getBoolean("share", true))
        private set

    fun share(on: Boolean) {
        sharing = on
        // Turning it off drops what is waiting to be sent.
        probes = Probes()
        prefs.edit().putBoolean("share", on).apply()
    }

    // Only a drive sends them.
    private var probed: Probes? = null
    private var probes: Probes
        get() = probed ?: Probes().also { probed = it }
        set(value) { probed = value }

    private fun sample(point: Point, way: Long?, road: Road?, accuracy: Double) {
        if (!sharing || accuracy > 25) return
        val now = System.currentTimeMillis().toULong()
        // Who may be standing in a queue and who parked depends on the road.
        val through = when {
            road?.fast == true -> Through.EXPRESSWAY
            road?.roadClass == "primary" || road?.roadClass == "secondary" -> Through.MAIN
            else -> Through.LOCAL
        }
        probes.add(point.lat, point.lon, way?.toULong(), now, through)
        for (probe in probes.ready(now)) {
            scope.launch {
                try {
                    watcher.community.probe(probe)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    // One sample less: nothing to tell the driver.
                    Log.w("unoMaps", "a speed sample was not taken", failed)
                }
            }
        }
    }

    /** Buildings drawn standing up. Off, the map is flatter and easier on the phone. */
    var buildings by mutableStateOf(prefs.getBoolean("buildings", true))
        private set

    fun showBuildings(on: Boolean) {
        buildings = on
        prefs.edit().putBoolean("buildings", on).apply()
    }

    /** The record of drives, kept on the phone. */
    val trips = TripLog(app)
    var cruising by mutableStateOf(false)
        private set
    /** The latest position is too rough to tell the road by. */
    var vague by mutableStateOf(false)
        private set
    var here by mutableStateOf<Pose?>(null)
        private set
    var roadName by mutableStateOf<String?>(null)
        private set
    /** The number of that road, as on its signs, where it goes by one. */
    var roadSign by mutableStateOf<RoadSign?>(null)
        private set
    private var trail = emptyList<Point>()
    private var matched: Matched? = null
    private var matchedAt: Point? = null
    private var askedAt: Point? = null
    private var askedTime = 0L
    /** Questions about the road: how many were asked, the newest one answered, and how many failed in a row. */
    private var asked = 0
    private var answered = 0
    private var unanswered = 0
    private val matching = MainScope()
    private var lastFix: Location? = null
    private val listener = LocationListener(::onFix)
    private var warner = SpeedWarner()

    /** Reports, cameras and sections on the road ahead, in both ways of driving. */
    val watcher: Watcher = Watcher(app, scope, Community(app), engine, trucks, Drones(app), Plugins(app, scope)) {
        settings.vehicle == Vehicle.Trailer || settings.vehicle == Vehicle.Truck
    }
    private var course = 0.0
    val ahead = RoadAhead(
        scope,
        truck = { trucks.driving },
        unnamed = {
            app.getString(
                when (it) {
                    AheadKind.Fuel -> R.string.category_fuel
                    AheadKind.Rest -> R.string.ahead_rest
                    AheadKind.Toll -> R.string.ahead_toll
                },
            )
        },
    )
    val bubble = Bubble(app, scope, this)

    /** Reports, jams and closures along the routes, offered and driven. */
    val routeWatch: RouteWatch = RouteWatch({ watcher.plugins }, { watcher.community }) { warnings.camerasBoth }

    /** Closures already answered with another way, or with the news that there is none. */
    private val rerouted = HashSet<String>()
    private var lookedForFaster = 0L
    private var watching: Job? = null

    /** The steps of the route being driven as they were when it was new, kept from its first fix. */
    private var freshSteps: Pair<Any, List<Pair<Double, Double>>>? = null

    /** The time on a route: the router's, and what reported jams add. */
    fun seconds(route: Route) = routeWatch.seconds(route)

    /** As `glance`, only the time. */
    suspend fun glanceSeconds(to: Place): Double? {
        val route = glance(to, emptyList()) ?: return null
        return route.seconds + routeWatch.of(route).delay()
    }

    /** Looks along the driven route again and again: for a road closed since, and for a way round a jam. */
    private suspend fun watchDrive() {
        while (true) {
            val trip = state.tripState as? TripState.Navigating
            val geometry = state.routeGeometry
            val steps = freshSteps?.takeIf { it.first === geometry }?.second
            if (trip == null || steps == null || changing) {
                delay(1_000)
                continue
            }
            try {
                val ahead = routeWatch.follow(
                    geometry, geometry.map { Point(it.lat, it.lng) }, steps, trip.progress.distanceRemaining,
                )
                val closed = ahead.filter {
                    it.heard.kind == "road_closed" && it.heard.confirmed && it.heard.id !in rerouted
                }
                if (closed.isNotEmpty()) {
                    rerouted += closed.map { it.heard.id }
                    goAround(trip)
                } else {
                    lookForFaster(trip)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "the road ahead could not be checked", failed)
            }
            // Sooner where the route has just changed, so that its reports are not missing for long.
            var waited = 0L
            while (waited < DRIVE_AGAIN_MS && state.routeGeometry === geometry) {
                delay(1_000)
                waited += 1_000
            }
        }
    }

    private suspend fun goAround(trip: TripState.Navigating) {
        val to = destination ?: return
        val route = withContext(Dispatchers.IO) { core.getRoutes(trip.userLocation, waypoints(to)) }.firstOrNull()
        val line = route?.geometry?.map { Point(it.lat, it.lng) }
        if (route == null || line == null || routeWatch.closedOn(line).isNotEmpty()) {
            watcher.tell(R.string.closed_ahead)
        } else if (driving) {
            switchTo(route)
            watcher.tell(R.string.rerouted_closed)
        }
    }

    private suspend fun lookForFaster(trip: TripState.Navigating) {
        val now = SystemClock.elapsedRealtime()
        // A quicker way is looked for only where something is slowing this one, and not all the time.
        if (routeWatch.delayAhead < JAMMED_SECONDS || now - lookedForFaster < 5 * 60_000 || others != null) return
        lookedForFaster = now
        val to = destination ?: return
        val routes = withContext(Dispatchers.IO) { core.getRoutes(trip.userLocation, waypoints(to)) }
        val best = routes.map { it to it.seconds + routeWatch.of(it).delay() }.minByOrNull { it.second } ?: return
        val saves = trip.progress.durationRemaining + routeWatch.delayAhead - best.second
        val current = state.routeGeometry.map { Point(it.lat, it.lng) }
        routeWatch.faster = if (saves >= 240 && !sameWay(best.first.geometry.map { Point(it.lat, it.lng) }, current)) {
            Faster(best.first, saves)
        } else null
    }

    /** A car is showing the drive on its own screen. */
    var inCar by mutableStateOf(false)

    /** Whether leaving the app during a drive shows the floating button rather than the small window. */
    /**
     * Over another app the speed pill floats. Not on a route, where the small window with the map is wanted, nor without
     * leave to draw over other apps.
     */
    val floats: Boolean get() = !inCar && !driving && settings.bubble && android.provider.Settings.canDrawOverlays(app)

    /** Driving mode was started only so that the pill has something to show. */
    private var forPill = false

    /** The driver is going to another app. From the map the pill goes along too, driving mode or not; a planned route is kept. */
    @SuppressLint("MissingPermission")
    fun goingOut() {
        if (cruising || !floats || destination != null || interrupted != null) return
        val fine = android.Manifest.permission.ACCESS_FINE_LOCATION
        if (app.checkSelfPermission(fine) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        startCruise()
        forPill = true
    }

    /** The pill was thrown away. Driving mode goes with it if it was only there for the pill; else its warnings go on. */
    fun pillDropped() = cameBack()

    /** Back in the app: the map again, if that is what was left. */
    fun cameBack() {
        if (!forPill) return
        forPill = false
        stopCruise()
    }
    private var roadsFor: List<GeographicCoordinate>? = null
    private var roadsJob: Job? = null
    private var announced: Int? = null
    private var request: Job? = null
    private var updates: Job? = null
    private var fixedAt: Pair<GeographicCoordinate, Long>? = null
    private var plannedFrom: Point? = null
    private var savedAt = 0L

    private fun loadInterrupted(): Place? =
        if (!resumable(prefs.getLong("driveAt", 0), System.currentTimeMillis())) null
        else placesFromJson(prefs.getString("drive", "[]")!!).lastOrNull()

    /** The stops the interrupted drive still had ahead. */
    fun interruptedStops(): List<Place> = placesFromJson(prefs.getString("drive", "[]")!!).dropLast(1)

    private fun remember(place: Place) {
        savedAt = System.currentTimeMillis()
        prefs.edit().putString("drive", placesToJson(stops + place)).putLong("driveAt", savedAt).apply()
    }

    /** When the interrupted drive was last under way. */
    fun interruptedAt(): Long = prefs.getLong("driveAt", 0)

    /**
     * The way to `to` from here as it would be planned now, to be shown before it is chosen: nothing on screen changes.
     * Null where it cannot be told.
     */
    suspend fun glance(to: Place, via: List<Place>): Route? {
        // A truck is routed by its real figures or not at all.
        if (trucks.driving && trucks.current?.confirmed != true) return null
        return try {
            val start = device.lastLocation()?.toUserLocation() ?: return null
            val points = (via + to).map { Waypoint(GeographicCoordinate(it.point.lat, it.point.lon), WaypointKind.BREAK) }
            // The library reads the response on the calling thread.
            withContext(Dispatchers.IO) { newCore().getRoutes(start, points) }.firstOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("unoMaps", "no look ahead at the route", error)
            null
        }
    }

    /** Sets off at once on a route already looked at. */
    fun resume(to: Place, via: List<Place>, route: Route) {
        stopCruise()
        cancel()
        stops = via
        core = newCore()
        turns = emptyList()
        destination = to
        plannedFrom = null
        routes = listOf(route)
        chosen = 0
        checkTruck()
        start(simulate = false)
    }

    fun forgetInterrupted() {
        interrupted = null
        prefs.edit().remove("drive").remove("driveAt").apply()
    }

    fun choose(route: Int) {
        chosen = route
        checkTruck()
    }

    fun toggleAvoidTolls() {
        avoidTolls = !avoidTolls
        prefs.edit().putBoolean("avoidTolls", avoidTolls).apply()
        planAgain()
    }

    fun toggleAvoidMotorways() {
        avoidMotorways = !avoidMotorways
        prefs.edit().putBoolean("avoidMotorways", avoidMotorways).apply()
        planAgain()
    }

    fun toggleAvoidFerries() {
        avoidFerries = !avoidFerries
        prefs.edit().putBoolean("avoidFerries", avoidFerries).apply()
        planAgain()
    }

    fun toggleAvoidUnpaved() {
        avoidUnpaved = !avoidUnpaved
        prefs.edit().putBoolean("avoidUnpaved", avoidUnpaved).apply()
        planAgain()
    }

    /** Also for the driver, after a route that could not be had. */
    fun planAgain() {
        val to = destination ?: return
        plan(to, plannedFrom, stops)
    }

    private fun waypoints(to: Place) = (stops + to).map {
        Waypoint(GeographicCoordinate(it.point.lat, it.point.lon), WaypointKind.BREAK)
    }

    /** The route being looked at or driven. */
    /** The road of the drive, or of the route being looked at; empty without one. */
    fun routeLine() = line()

    private fun line() = (if (driving) state.routeGeometry else preview?.geometry.orEmpty()).map { Point(it.lat, it.lng) }

    /** The road ahead, for searching along it. */
    fun corridor(): List<Point> {
        val car = (state.tripState as? TripState.Navigating)?.snappedUserLocation?.coordinates
        return aheadLine(line(), car?.let { Point(it.lat, it.lng) })
    }

    fun askStop(replacing: Int? = null) {
        editing = replacing
        addingStop = true
        searchForStop = true
    }

    fun leaveAdding() {
        addingStop = false
        searchForStop = false
        editing = null
    }

    /** A truck's driver sees what the route was checked against before setting off. */
    fun startWhenPlanned() {
        startAsked = !trucks.driving
    }

    fun started() {
        startAsked = false
    }

    /** The stops and the destination, in the order they are driven. */
    fun waypointList(): List<Place> = stops + listOfNotNull(destination)

    /**
     * On the way, a stop goes where it adds least. Before setting off it goes last and becomes the destination, to be
     * pulled elsewhere in the list.
     */
    fun addStop(place: Place) {
        val replacing = editing
        leaveAdding()
        if (driving && replacing == null) {
            if (stops.size < MAX_STOPS) changeStops(insertStop(stops, place, line()) { it.point })
            return
        }
        val all = waypointList()
        if (replacing != null && replacing in all.indices) arrange(all.toMutableList().also { it[replacing] = place })
        else if (all.size <= MAX_STOPS) arrange(all + place)
    }

    fun removeWaypoint(index: Int) {
        val all = waypointList()
        if (all.size > 1) arrange(all.filterIndexed { i, _ -> i != index })
    }

    fun moveWaypoint(from: Int, to: Int) {
        val all = waypointList()
        val now = moved(all, from, to)
        if (now != all) arrange(now)
    }

    private fun arrange(all: List<Place>) {
        if (all.isEmpty()) return
        // Planning afresh would end a drive: on the way only the route under the car is replaced.
        if (driving) changeStops(all.dropLast(1), all.last()) else plan(all.last(), plannedFrom, all.dropLast(1))
    }

    private fun changeStops(to: List<Place>, end: Place? = destination) {
        if (!driving) {
            stops = to
            return planAgain()
        }
        val trip = state.tripState as? TripState.Navigating ?: return
        if (end == null) return
        val before = stops
        val was = destination
        stops = to
        destination = end
        keepRoute()
        changing = true
        loading = true
        request = scope.launch {
            try {
                val route = withContext(Dispatchers.IO) { core.getRoutes(trip.userLocation, waypoints(end)) }.first()
                if (simulating) locations.enableSimulationOn(route)
                core.replaceRoute(route)
                remember(end)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("unoMaps", "no route through the stops", error)
                stops = before
                destination = was
                watcher.tell(if (trucks.driving) R.string.truck_no_route else R.string.routing_failed)
            } finally {
                changing = false
                loading = false
            }
        }
    }

    /** `from` is used only if the phone has no position of its own to give. */
    fun plan(to: Place, from: Point?, via: List<Place> = emptyList()) {
        // Kept over planning again, as when a stop is added or the vehicle changed.
        val back = cruising || (fromDriving && destination != null)
        stopCruise()
        cancel()
        fromDriving = back
        stops = via
        core = newCore()
        turns = emptyList()
        destination = to
        plannedFrom = from
        // A truck is routed by its real figures or not at all.
        if (trucks.driving && trucks.current?.confirmed != true) {
            failed = R.string.truck_confirm
            return
        }
        loading = true
        request = scope.launch {
            try {
                val fix = try {
                    device.lastLocation()?.toUserLocation()
                } catch (notAllowed: SecurityException) {
                    null
                }
                val start = fix ?: from?.let {
                    UserLocation(GeographicCoordinate(it.lat, it.lon), 10.0, null, java.time.Instant.now(), null)
                }
                if (start == null) {
                    failed = R.string.no_location
                    loading = false
                    return@launch
                }
                // The library reads the response on the calling thread.
                routes = withContext(Dispatchers.IO) { core.getRoutes(start, waypoints(to)) }
                if (routes.isEmpty()) failed = if (trucks.driving) R.string.truck_no_route else R.string.no_route
                checkTruck()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("unoMaps", "routing failed", error)
                failed = if (trucks.driving) R.string.truck_no_route else R.string.routing_failed
            }
            loading = false
        }
    }

    /** `simulate` drives the route by itself, to try it out or to test without a car. */
    fun start(simulate: Boolean) {
        val route = preview ?: return
        simulating = simulate
        watcher.simulated = simulate
        if (simulate) {
            // The core starts from the last fix it saw, so the drive must begin at the start of this route.
            // Debug builds can be told to drive faster, to soak-test long routes.
            simulator.warpFactor = (if (BuildConfig.DEBUG) prefs.getInt("simWarp", 1) else 1).toUInt()
            locations.enableSimulationOn(route)
        } else {
            locations.disableSimulation()
        }
        warner = SpeedWarner()
        announced = null
        fixedAt = null
        driving = true
        tripProgress.reset()
        stopsAlong = null
        standing.reset(SystemClock.elapsedRealtime())
        watcher.start()
        probes = Probes()
        interrupted = null
        destination?.let(::remember)
        engine.mode = sound
        engine.start()
        core.spokenInstructionObserver = voice
        core.startNavigation(route)
        rerouted.clear()
        lookedForFaster = 0
        watching = scope.launch { watchDrive() }
        updates = scope.launch {
            core.state.collectLatest { new ->
                state = new
                if (new.routeGeometry !== roadsFor && new.routeGeometry.isNotEmpty()) loadRoads(new.routeGeometry)
                when (val trip = new.tripState) {
                    is TripState.Navigating -> measure(trip)
                    is TripState.Complete -> arrived()
                    // Stopped from outside this screen, by the button on the notification.
                    is TripState.Idle -> cancel()
                }
            }
        }
    }

    private fun measure(trip: TripState.Navigating) {
        val at = trip.userLocation
        standing.fix(Point(at.coordinates.lat, at.coordinates.lng), SystemClock.elapsedRealtime())
        // Simulated fixes carry no speed, so work it out from the distance covered.
        val measured = at.speed?.value ?: fixedAt?.let { (from, time) ->
            val seconds = (SystemClock.elapsedRealtime() - time) / 1000.0 * if (simulating) simulator.warpFactor.toInt() else 1
            val to = at.coordinates
            if (seconds <= 0) null else distanceMetres(Point(from.lat, from.lng), Point(to.lat, to.lng)) / seconds
        }
        val before = fixedAt?.first
        fixedAt = at.coordinates to SystemClock.elapsedRealtime()
        // A stop passed is a stop done with.
        val left = trip.remainingWaypoints.size - 1
        if (!changing && left in 0 until stops.size) {
            stops = stops.takeLast(left)
            destination?.let(::remember)
        }
        // Keeps the record of a long drive from going stale.
        if (System.currentTimeMillis() - savedAt > 60_000) destination?.let(::remember)
        speed = measured?.let { (it * 3.6).roundToInt() }
        turn = upcoming(trip)
        val geometry = state.routeGeometry
        if (freshSteps?.first !== geometry) {
            freshSteps = geometry to trip.remainingSteps.map { it.distance to it.duration }
        }
        routeWatch.moved(trip.progress.distanceRemaining)
        ahead.update(
            geometry, { geometry.map { Point(it.lat, it.lng) } },
            Point(trip.snappedUserLocation.coordinates.lat, trip.snappedUserLocation.coordinates.lng),
            trip.progress.distanceRemaining, SystemClock.elapsedRealtime(), roads,
        )

        val snapped = Point(trip.snappedUserLocation.coordinates.lat, trip.snappedUserLocation.coordinates.lng)
        val road = roadAt(roads, snapped)
        roadName = nameAt(roads, snapped, trip.remainingSteps.firstOrNull()?.roadName)
        roadSign = stretchAt(roads, snapped)?.sign
        // A simulated drive says nothing about the road.
        if (!simulating) {
            val raw = Point(at.coordinates.lat, at.coordinates.lng)
            val under = stretchAt(roads, raw)
            sample(raw, under?.way, under?.road, at.horizontalAccuracy)
        }
        course = trip.snappedUserLocation.courseOverGround?.degrees?.toDouble()
            ?: before?.let { heading(Point(it.lat, it.lng), Point(at.coordinates.lat, at.coordinates.lng)) }
            ?: course
        watcher.onFix(
            Fix(
                snapped, course, speed, trip.remainingSteps.firstOrNull()?.roadName, road?.fast == true,
                at.horizontalAccuracy, state.routeGeometry.map { Point(it.lat, it.lng) },
                named = trip.remainingSteps.mapNotNull { step ->
                    step.roadName?.takeIf { it.isNotBlank() }?.let { name ->
                        Named(name, step.geometry.map { Geo(it.lat, it.lng) })
                    }
                },
            ),
        )
        judge(speedLimitKmh(trip.annotationJson), road)
        if (!simulating) {
            trips.fix(
                snapped, (measured ?: 0.0) * 3.6, course, at.horizontalAccuracy, limit?.sure,
                roadName,
            )
        }
    }

    private fun judge(signed: Int?, road: Road?) {
        // At a camera and in a section their own limit counts, with a tolerance of its own.
        // One for the other direction says nothing of this one's limit.
        // From 500 metres whatever distance the driver chose to be warned at: until then it is only shown as coming.
        val camera = listOfNotNull(watcher.warning, watcher.coming?.takeIf { !it.uncertain })
            .firstOrNull { categoryOf(it.spot.kind) == Category.CAMERA && it.distance < 500 && !it.otherSide }
        val section = watcher.section
        val own = camera?.spot?.limit ?: section?.limit
        val settings = if (camera == null && section == null) settings else settings.copy(
            tolerance = settings.cameraTolerance, toleranceOutside = settings.cameraTolerance,
            toleranceFast = settings.cameraTolerance, percent = false,
        )
        limit = limitFor(own?.toInt() ?: signed, road, settings.vehicle)
        overtakingBanned = trucks.current?.let { noOvertaking(it.weight, road, signed) } == true
        limit?.sure?.let {
            if (it != announced && announced != null && settings.announceLimits) say(app.getString(R.string.say_limit, it))
            announced = it
        }
        val status = warner.update(speed, limit?.sure, road, settings, SystemClock.elapsedRealtime())
        colour = status.colour
        if (status.alert != SpeedAlert.None) alert(status.alert)
    }

    private fun upcoming(trip: TripState.Navigating): Turn? =
        trip.remainingSteps.getOrNull(1)?.geometry?.firstOrNull()?.let { turnAt(turns, Point(it.lat, it.lng)) }

    private fun withLanes(instruction: SpokenInstruction): SpokenInstruction {
        // Only where there is still time to change lane, and not so early that it is forgotten.
        if (instruction.triggerDistanceBeforeManeuver !in 150.0..2_100.0) return instruction
        val trip = core.state.value.tripState as? TripState.Navigating ?: return instruction
        val advice = upcoming(trip)?.let { laneAdvice(it.lanes) } ?: return instruction
        val phrase = app.resources.getStringArray(advice.words)[advice.index]
        return instruction.copy(text = "${instruction.text} $phrase", ssml = null)
    }

    /** Looks up what kind of road the route runs on, a piece at a time: one long request stops the server. */
    private fun loadRoads(route: List<GeographicCoordinate>) {
        roadsFor = route
        roadsJob?.cancel()
        roads = emptyList()
        roadsJob = scope.launch {
            for (piece in pieces(route.map { Point(it.lat, it.lng) }, 40_000.0)) {
                try {
                    val request = roadRequest(piece)
                    val answer = Backend.ask("/v1/match", request) {
                        http("${BuildConfig.VALHALLA_URL}/trace_attributes", request)
                    }
                    roads = roads + withContext(Dispatchers.Default) { parseRoads(answer) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    // Without it only the signed limits are shown, which is safe.
                    Log.w("unoMaps", "no road details for part of the route", failed)
                }
            }
        }
    }

    private fun say(text: String) = engine.say(text, Priority.Info)

    /** Says what the driver asked for aloud. */
    fun answer(text: String) = say(text)

    private fun alert(alert: SpeedAlert) {
        val severe = alert == SpeedAlert.Severe
        if (settings.vibrate) {
            app.getSystemService(Vibrator::class.java)
                .vibrate(VibrationEffect.createOneShot(if (severe) 1_000L else 400L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        when (settings.style) {
            WarningStyle.Visual -> Unit
            WarningStyle.Chime -> engine.chime(severe)
            WarningStyle.Voice ->
                limit?.let { engine.say(app.getString(R.string.say_slow_down, it.kmh), Priority.Warning) }
        }
    }

    private var arrival: Job? = null

    private fun arrived() {
        if (arrival?.isActive == true) return
        arrival = scope.launch {
            // Leaves the last instruction up, and lets it finish speaking.
            delay(8_000)
            leave()
        }
    }

    fun findOthers() {
        val trip = state.tripState as? TripState.Navigating ?: return
        val to = destination ?: return
        others = emptyList()
        loading = true
        request = scope.launch {
            try {
                others = withContext(Dispatchers.IO) { core.getRoutes(trip.userLocation, waypoints(to)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("unoMaps", "routing failed", error)
                others = null
            }
            loading = false
        }
    }

    fun keepRoute() {
        request?.cancel()
        loading = false
        others = null
    }

    fun switchTo(route: Route) {
        keepRoute()
        if (!driving) return
        if (simulating) locations.enableSimulationOn(route)
        core.replaceRoute(route)
    }

    /** The caller has made sure the location permission is granted. */
    @SuppressLint("MissingPermission")
    fun startCruise() {
        if (cruising) return
        cancel()
        forgetInterrupted()
        cruising = true
        standing.reset(SystemClock.elapsedRealtime())
        watcher.start()
        probes = Probes()
        warner = SpeedWarner()
        announced = null
        engine.mode = sound
        engine.start()
        val manager = app.getSystemService(LocationManager::class.java)
        manager.precisely(1_000L, app.mainExecutor, listener)
        // The map knew the place a moment ago: the limit need not wait for the next fix.
        manager.recent(within = 10_000)?.let(::onFix)
        try {
            ContextCompat.startForegroundService(app, Intent(app, DriveService::class.java))
        } catch (refused: IllegalStateException) {
            Log.w("unoMaps", "no background service: warnings only while the app is in front", refused)
        }
    }

    /** Which way the car was going when driving mode was left, for the map that takes over from it. */
    var lastBearing = 0.0
        private set

    fun stopCruise() {
        if (!cruising) return
        here?.bearing?.let { lastBearing = it }
        cruising = false
        watcher.stop()
        trips.save()
        app.getSystemService(LocationManager::class.java).removeUpdates(listener)
        // Still on its way to the foreground, it stops itself on getting there.
        if (DriveService.up) app.stopService(Intent(app, DriveService::class.java))
        matching.coroutineContext.cancelChildren()
        engine.shutdown()
        trail = emptyList()
        matched = null
        matchedAt = null
        askedAt = null
        unanswered = 0
        lastFix = null
        vague = false
        here = null
        roadName = null
        roadSign = null
        speed = null
        limit = null
        overtakingBanned = false
        colour = SpeedColour.Normal
    }

    private fun onFix(fix: Location) {
        if (!cruising) return
        vague = !precise(if (fix.hasAccuracy()) fix.accuracy else null)
        if (vague) {
            // Of no use for the road or its warnings, but until there is a better one the map can show about where.
            if (lastFix == null) here = Pose(fix.latitude, fix.longitude, 0.0)
            return
        }
        val point = Point(fix.latitude, fix.longitude)
        standing.fix(point, SystemClock.elapsedRealtime())
        val previous = lastFix
        val measured = if (fix.hasSpeed()) fix.speed.toDouble() else previous?.let {
            val seconds = (fix.elapsedRealtimeNanos - it.elapsedRealtimeNanos) / 1e9
            // A jump of the position is not a speed.
            if (seconds <= 0) null
            else (distanceMetres(Point(it.latitude, it.longitude), point) / seconds).takeIf { speed -> speed < 90 }
        }
        lastFix = fix
        speed = measured?.let { (it * 3.6).roundToInt() }
        // Standing still, a compass bearing wanders; keep pointing the way the car was going.
        val moving = (measured ?: 0.0) > 1.5
        // Not every fix says which way it is heading, so fall back to the way it came.
        val bearing = when {
            !moving -> null
            fix.hasBearing() -> fix.bearing.toDouble()
            else -> previous?.let { heading(Point(it.latitude, it.longitude), point) }
        }
        here = Pose(point.lat, point.lon, bearing ?: here?.bearing ?: 0.0)
        trail = extend(trail, point)
        match(point, bearing)
        val current = under(point)
        roadName = current?.name
        roadSign = current?.sign
        watcher.onFix(
            Fix(
                point, here!!.bearing, speed, current?.name, current?.road?.fast == true,
                if (fix.hasAccuracy()) fix.accuracy.toDouble() else 10.0, null,
                line = current?.line.orEmpty(),
            ),
        )
        sample(point, current?.way, current?.road, if (fix.hasAccuracy()) fix.accuracy.toDouble() else 10.0)
        judge(current?.signed, current?.road)
        trips.fix(
            point, (measured ?: 0.0) * 3.6, here!!.bearing, if (fix.hasAccuracy()) fix.accuracy.toDouble() else 10.0,
            limit?.sure, current?.name,
        )
    }

    /** The road at `point`. Out of date is as good as unknown: one from further back may be another road. */
    private fun under(point: Point) = matched.takeIf { matchedAt?.let { distanceMetres(it, point) < 200 } == true }

    private fun match(point: Point, bearing: Double?) {
        val now = SystemClock.elapsedRealtime()
        val waited = now - askedTime
        val moved = askedAt?.let { distanceMetres(it, point) }
        val due = when {
            moved == null -> true
            // After a failure also standing still, but ever less often while nobody answers.
            unanswered > 0 -> moved >= 30 || waited >= minOf(2_000L shl minOf(unanswered - 1, 4), 30_000L)
            else -> moved >= askEvery(under(point), point)
        }
        // One lost on the way must not hold up the next, and a slow line is not to be flooded either.
        if (!due || matching.coroutineContext.job.children.any { it.isActive } && waited < 3_000) return
        askedAt = point
        askedTime = now
        val number = ++asked
        val shape = asking(trail, bearing)
        // From one point the road is the likeliest one: good for its limit, not for saying how others drive on it.
        val guess = trail.size < 2
        matching.launch {
            try {
                val request = matchRequest(shape)
                val found = parseMatch(
                    Backend.ask("/v1/match", request, soon = true) {
                        http("${BuildConfig.VALHALLA_URL}/trace_attributes", request, 5_000)
                    },
                )
                unanswered = 0
                // A newer one was quicker.
                if (number < answered) return@launch
                answered = number
                matched = if (guess) found?.copy(line = emptyList(), way = null) else found
                matchedAt = point
                // Shown now, not with the next fix.
                val current = lastFix?.let { under(Point(it.latitude, it.longitude)) }
                roadName = current?.name
                roadSign = current?.sign
                judge(current?.signed, current?.road)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                // No answer means no limit shown, and no warning.
                unanswered++
                Log.w("unoMaps", "could not tell which road this is", failed)
            }
        }
    }

    fun choose(mode: SoundMode) {
        sound = mode
        engine.mode = mode
        prefs.edit().putString("sound", mode.name).apply {
            if (mode != SoundMode.Muted) putString("audible", mode.name)
        }.apply()
    }

    /** The one button there is room for in picture-in-picture: silence, and back to what was heard before. */
    fun toggleMute() {
        val before = SoundMode.entries.firstOrNull { it.name == prefs.getString("audible", null) } ?: SoundMode.All
        choose(if (muted) before else SoundMode.Muted)
    }

    fun change(to: SpeedSettings) {
        val vehicle = settings.vehicle
        settings = to
        prefs.edit().putString("speed", to.toJson()).apply()
        warner = SpeedWarner()
        Rider.on = to.vehicle == Vehicle.Motorcycle
        watcher.configure()
        if (to.vehicle != vehicle) vehicleChanged()
    }

    fun change(to: WarningSettings) {
        warnings = to
        engine.settings = to
        prefs.edit().putString("warnings", to.toJson()).apply()
        watcher.configure()
    }

    /** Lets the driver hear the chosen volume and output. */
    fun testSound() {
        engine.chime(priority = Priority.Info, test = true)
        engine.say(app.getString(R.string.say_test), Priority.Info, test = true)
    }

    init {
        // Reports along every route on offer, for as long as it is on offer.
        scope.launch {
            snapshotFlow { routes to others.orEmpty() }.collectLatest { (offered, during) ->
                val all = offered + during
                if (all.isEmpty()) return@collectLatest
                while (true) {
                    try {
                        routeWatch.look(all)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failed: Exception) {
                        Log.w("unoMaps", "nothing known along the routes", failed)
                    }
                    delay(LOOK_AGAIN_MS)
                }
            }
        }
        watcher.prefetch()
        Marker.load(app)
        Rider.on = settings.vehicle == Vehicle.Motorcycle
        scope.launch {
            while (true) {
                delay(60_000)
                endIfParked()
            }
        }
    }

    /** The route was asked for from driving mode, which leaving it goes back to. */
    private var fromDriving = false

    /** The driver is done with the route: back to driving mode if that is where it was started, else to the map. */
    @SuppressLint("MissingPermission")
    fun leave() {
        val back = fromDriving
        cancel()
        // Driving mode was on, so the position is allowed.
        if (back) startCruise()
    }

    /** Ends the drive, or drops the preview. */
    fun cancel() {
        fromDriving = false
        request?.cancel()
        updates?.cancel()
        arrival?.cancel()
        if (driving) {
            core.stopNavigation()
            watcher.stop()
            trips.save()
            engine.shutdown()
            locations.disableSimulation()
            // Ended by the driver or by arriving, so there is nothing to resume.
            forgetInterrupted()
        }
        driving = false
        simulating = false
        watcher.simulated = false
        destination = null
        stops = emptyList()
        leaveAdding()
        startAsked = false
        ahead.clear()
        watching?.cancel()
        routeWatch.clear()
        freshSteps = null
        routes = emptyList()
        chosen = 0
        truckJob?.cancel()
        truckCheck = null
        loading = false
        failed = null
        others = null
        state = NavigationState()
        speed = null
        limit = null
        overtakingBanned = false
        colour = SpeedColour.Normal
        turn = null
        roadName = null
        roadSign = null
        roadsJob?.cancel()
        roads = emptyList()
        roadsFor = null
    }
}
