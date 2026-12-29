package pl.unomaps

import android.os.SystemClock
import uniffi.unomaps_core.CarBrand
import uniffi.unomaps_core.enforcementAllowed
import uniffi.unomaps_core.cellsAround
import java.time.Instant
import android.content.Context
import kotlin.math.roundToInt
import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import kotlin.random.Random
import kotlin.math.abs
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.unomaps_core.Alerts
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Kind
import uniffi.unomaps_core.Named
import uniffi.unomaps_core.RouteCheck
import uniffi.unomaps_core.SectionEvent
import uniffi.unomaps_core.SectionView
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.Warning
import uniffi.unomaps_core.categoryOf
import uniffi.unomaps_core.movedBack
import uniffi.unomaps_core.roadKey
import uniffi.unomaps_core.sameEventSpot
import uniffi.unomaps_core.Fix as CoreFix

/** A reported camera this near one from the map is that camera. The node's rule. */
private const val SAME_CAMERA = 300.0

/** Where the car is and where it is going, as either way of driving knows it. */
data class Fix(
    val point: Point,
    val course: Double,
    val speed: Int?,
    /** The road's name, if known. */
    val road: String?,
    val motorway: Boolean,
    /** Metres. */
    val accuracy: Double,
    /** The route being driven; null without one. */
    val route: List<Point>?,
    /** The named roads along it. */
    val named: List<Named> = emptyList(),
    /** The road under the car as the map draws it, for placing a report; empty if not known. */
    val line: List<Point> = emptyList(),
)

private fun Point.geo() = Geo(lat, lon)

private fun Int?.kmh() = this?.coerceAtLeast(0)?.toUInt()

private val Enforcement = setOf(Category.POLICE, Category.CAMERA)

/** How long "still there?" waits for an answer. */
const val ASK_MS = 15_000L

/** A warning's name, with the figure of a lorry limit: "Low bridge 3.5 m". */
fun spotName(context: Context, spot: Spot): String {
    val name = context.getString(kindLabel(spot.kind))
    // "Other" tells the driver nothing to look for.
    spot.brand?.takeIf { it != CarBrand.OTHER }?.let { return "$name · ${context.getString(brandLabel(it))}" }
    val size = spot.size?.takeIf { categoryOf(spot.kind) == Category.TRUCK } ?: return name
    val unit = if (spot.kind == "weight_limit") "t" else "m"
    return "$name ${figure(size)} $unit"
}

/** As shown, not as said aloud: with whose word it is, when a plugin brought it. */
fun spotNameAndSource(context: Context, spot: Spot): String =
    listOfNotNull(spotName(context, spot), PluginNames.of(spot.id)).joinToString(" · ")

/** The limit a speed camera holds this vehicle to, if known. One for the other direction says nothing of this one's. */
fun limitToSay(spot: Spot, otherSide: Boolean, heavy: Boolean, fast: Boolean): Int? {
    if (otherSide || spot.kind !in setOf("camera", "speed_camera")) return null
    val signed = spot.limit?.toInt() ?: return null
    return if (heavy) heavyLimit(signed, fast) else signed
}

@StringRes
fun brandLabel(brand: CarBrand): Int = when (brand) {
    CarBrand.BMW -> R.string.brand_bmw
    CarBrand.SKODA -> R.string.brand_skoda
    CarBrand.VOLKSWAGEN -> R.string.brand_volkswagen
    CarBrand.KIA -> R.string.brand_kia
    CarBrand.FORD -> R.string.brand_ford
    CarBrand.OPEL -> R.string.brand_opel
    CarBrand.TOYOTA -> R.string.brand_toyota
    CarBrand.HYUNDAI -> R.string.brand_hyundai
    CarBrand.CUPRA -> R.string.brand_cupra
    CarBrand.AUDI -> R.string.brand_audi
    CarBrand.MERCEDES -> R.string.brand_mercedes
    CarBrand.OTHER -> R.string.brand_other
}

@StringRes
fun kindLabel(kind: String): Int = when (kind) {
    "low_bridge" -> R.string.kind_low_bridge
    "weight_limit" -> R.string.kind_weight_limit
    "width_limit" -> R.string.kind_width_limit
    "length_limit" -> R.string.kind_length_limit
    "no_trucks" -> R.string.kind_no_trucks
    "no_hazmat" -> R.string.kind_no_hazmat
    "parking_full" -> R.string.kind_parking_full
    "inspection" -> R.string.kind_inspection
    // Trips and watched reports from before may still name hidden police.
    "police", "police_hidden" -> R.string.kind_police
    "police_unmarked" -> R.string.kind_police_unmarked
    "speed_camera", "camera" -> R.string.kind_camera
    "red_light" -> R.string.kind_red_light
    "crash" -> R.string.kind_crash
    "crash_major" -> R.string.kind_crash_major
    "crash_pile_up" -> R.string.kind_crash_pile_up
    "stopped_car" -> R.string.kind_stopped_car
    "object" -> R.string.kind_object
    "animal" -> R.string.kind_animal
    "pothole" -> R.string.kind_pothole
    "ice" -> R.string.kind_ice
    "fog" -> R.string.kind_fog
    "flood" -> R.string.kind_flood
    "lane_blocked" -> R.string.kind_lane_blocked
    "road_closed" -> R.string.kind_road_closed
    "jam" -> R.string.kind_jam
    "standstill" -> R.string.kind_standstill
    "drone" -> R.string.kind_drone
    "drone_declared" -> R.string.kind_drone_declared
    "drone_detected" -> R.string.kind_drone_detected
    "wrong_limit" -> R.string.kind_wrong_limit
    "missing_road" -> R.string.kind_missing_road
    else -> R.string.kind_hazard
}

/**
 * Fetches what is around and passes each position to the core's alert engine, which decides what concerns this driver;
 * shows and sounds what it says, and sends what the driver reports.
 */
private val mapErrors = setOf(Kind.NOT_ON_MY_ROAD, Kind.WRONG_LIMIT, Kind.MISSING_ROAD)

class Watcher(
    private val app: Application,
    private val scope: CoroutineScope,
    val community: Community,
    private val voice: Voice,
    private val trucks: Trucks,
    private val drones: Drones,
    val plugins: Plugins,
    private val heavy: () -> Boolean,
) {
    var area by mutableStateOf(Area())
        private set
    var warning by mutableStateOf<Warning?>(null)
        private set
    /** The next thing within reach, for the speed pill to carry from far off. */
    var coming by mutableStateOf<Warning?>(null)
        private set
    /** The warning after that one, if the driver asked to see it. */
    var next by mutableStateOf<Warning?>(null)
        private set
    var section by mutableStateOf<SectionView?>(null)
        private set
    /** A report just passed: was it there? */
    var ask by mutableStateOf<Spot?>(null)
        private set
    /** What happened to the last report or vote, for a moment. */
    var notice by mutableStateOf<Int?>(null)
        private set

    /** Others liked what this phone reported or liked: said once no warning needs the screen. */
    var thanks by mutableStateOf<Thanks?>(null)
        private set

    fun thanked() {
        thanks = null
    }

    private var alerts = Alerts()
    private var fix: Fix? = null
    /** The last position good enough to report from, and when. */
    private var good: Pair<Fix, Long>? = null
    private var polling: Job? = null
    private var ticking: Job? = null
    private var asking: Job? = null
    private var checking: Job? = null

    private val settings get() = voice.settings

    /** Answer "still there?" by swiping. */
    val swipe get() = settings.swipe

    fun start() {
        if (polling?.isActive == true) return
        running = true
        configure()
        polling = scope.launch {
            launch {
                while (isActive) {
                    community.prepare()
                    delay(Random.nextLong(10 * 60_000, 30 * 60_000))
                }
            }
            while (isActive) {
                fix?.let { refresh(it.point) }
                // Often enough that a report reaches a second phone in under ten seconds.
                delay(4_000)
            }
        }
        // In a tunnel no position comes, yet a section goes on.
        ticking = scope.launch {
            while (isActive) {
                delay(1_000)
                alerts.tick(now())?.let { section = it }
            }
        }
    }

    /** Fetches the day's tokens when the app opens, at a moment of its own, well before any is used. */
    fun prefetch() {
        scope.launch {
            delay(Random.nextLong(2_000, 30_000))
            community.prepare()
        }
    }

    fun stop() {
        running = false
        drones.deafen()
        plugins.stop()
        polling?.cancel()
        ticking?.cancel()
        checking?.cancel()
        asking?.cancel()
        fix = null
        good = null
        alerts.close()
        alerts = Alerts()
        toldDrones.clear()
        warning = null
        coming = null
        next = null
        section = null
        ask = null
        banSaid = false
        abroadSaid = false
    }

    /** After the driver changes what to hear of. */
    fun configure() {
        alerts.setSettings(settings.alerts(heavy()))
        // The radios listen only while driving, and only if asked to.
        if (running && settings.droneScan) drones.listen() else drones.deafen()
    }

    private var running = false
    /** A drive that is only being played through: no driver for others to count. */
    var simulated = false
    private var abroadSaid = false
    /** What the node last said, without what this phone adds to it. */
    private var told: Area? = null

    /** Whether to offer the reports only lorry drivers make. */
    val truck get() = trucks.driving

    private var banSaid = false

    /** Once a drive: a ban on heavy lorries that holds now or starts within the hour. */
    private fun sayBan() {
        val driven = trucks.current
        if (banSaid || driven == null || banFor(driven, Instant.now(), 3600.0) == null) return
        banSaid = true
        tell(R.string.truck_ban_soon)
        voice.say(app.getString(R.string.truck_ban_soon), Priority.Warning)
    }

    private fun now() = System.currentTimeMillis().toULong()

    private suspend fun refresh(point: Point) {
        try {
            var failure: Exception? = null
            try {
                told = community.around(point, driving = running && !simulated)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                // What this phone finds by itself is still shown.
                failure = failed
                // A count from before says nothing about now.
                told = told?.copy(drivers = 0)
            }
            val cells = cellsAround(point.lat, point.lon)
            // Without the node: what the downloaded areas hold, and the reports of its last answer still running. Not the
            // area shown a moment ago, which already has the drones and lorry limits added to it.
            val told = told ?: withContext(Dispatchers.IO) {
                parseArea((app as App).offline.store.around(cells, System.currentTimeMillis() / 1000))
            }
            // What the plugins bring is added to it, as of their last answers: nothing here waits for them.
            val all = told.with(plugins.around(point, fix?.course))
            val drones = if (Category.DRONE in settings.off) emptyList() else drones.spots(cells)
            // What concerns only lorries is shown only to them, with the mapped limits this one does not meet.
            val spots = if (trucks.driving) {
                val route = fix?.route?.map { Geo(it.lat, it.lon) }
                all.spots + trucks.spots(route, Geo(point.lat, point.lon), cells)
            } else {
                all.spots.filter { categoryOf(it.kind) != Category.TRUCK }
            }
            // Outside Poland police and camera warnings are off.
            val here = enforcementAllowed(point.lat, point.lon)
            val shown = if (here) spots else spots.filter { categoryOf(it.kind) !in Enforcement }
            area = all.copy(spots = shown + drones, sections = if (here) all.sections else emptyList())
            tellOfDrones(drones, shown, Point(point.lat, point.lon))
            if (!here && !abroadSaid) {
                abroadSaid = true
                tell(R.string.abroad_off)
            }
            alerts.setArea(area.spots.filterNot { community.mine(it.id) }, area.sections)
            sayBan()
            if (failure != null) throw failure
            community.claim()
            community.thanks()?.let { thanks = thanks?.plus(it) ?: it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "nothing from the node", failed)
        }
    }

    fun onFix(now: Fix) {
        val first = fix == null
        fix = now
        if (now.accuracy <= 50) good = now to System.currentTimeMillis()
        if (first) scope.launch { refresh(now.point) }
        val outcome = alerts.onFix(
            CoreFix(
                now.point.geo(), now.course, now.speed.kmh(), now.road, now.motorway, now.accuracy,
                now.route?.map { it.geo() }, now(), now.named,
            ),
        )
        warning = outcome.warning
        coming = outcome.coming
        next = outcome.next
        section = outcome.section
        outcome.announce?.let(::announce)
        outcome.close?.let {
            if (settings.closeBeep && settings.sound(categoryOf(it.spot.kind), it.spot.kind) != Sound.Silent) voice.chime()
        }
        outcome.events.forEach(::announce)
        // Of a plugin's marker it is asked only if the plugin takes the answer, which no plugin does of a camera.
        outcome.passed?.takeIf {
            !community.settled(it.id) &&
                (pluginOf(it.id) == null || plugins.takesVotes(it.id) && categoryOf(it.kind) != Category.CAMERA)
        }?.let(::confirm)
        outcome.check?.let(::check)
    }

    /** Asks the router what the engine wants to know. */
    private fun check(check: RouteCheck) {
        checking = scope.launch {
            val answer = try {
                // A line with no data behind it can hang for longer than the thing takes to reach.
                withTimeoutOrNull(5_000) {
                    Backend.ask("/v1/route", check.request) {
                        http("${BuildConfig.VALHALLA_URL}/route", check.request, timeout = 5_000, json = true)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "could not check the road ahead", failed)
                null
            }
            alerts.checked(check, answer)
        }
    }

    /** Drones already told of on this drive. */
    private val toldDrones = mutableSetOf<String>()

    /** A drone farther off than the warnings reach, but by the road ahead or by police. */
    private fun tellOfDrones(drones: List<Spot>, spots: List<Spot>, car: Point) {
        if (drones.isEmpty()) return
        val heard = drones.map {
            DroneAt(it.id, Point(it.at.lat, it.at.lon), it.size ?: 0.0, declared = it.kind == "drone_declared")
        }
        val police = spots.filter { categoryOf(it.kind) == Category.POLICE }.map { Point(it.at.lat, it.at.lon) }
        val ahead = fix?.route?.let { aheadLine(it, car) }.orEmpty()
        val news = dronesToTell(heard, car, ahead, police).filter { toldDrones.add(it.first.id) }
        val (drone, byPolice) = news.firstOrNull() ?: return
        val sound = settings.sound(Category.DRONE, null)
        val words = when {
            drone.declared && byPolice -> R.string.drone_declared_police
            drone.declared -> R.string.drone_declared_route
            byPolice -> R.string.drone_detected_police
            else -> R.string.drone_detected_route
        }
        tell(words)
        if (sound == Sound.Chime) voice.chime()
        if (sound == Sound.Voice) voice.say(app.getString(words), Priority.Warning)
    }

    /** The limit at a camera warned of: what the voice says and the card shows. */
    fun limitThere(warning: Warning): Int? = limitToSay(warning.spot, warning.otherSide, heavy(), fix?.motorway == true)

    private fun announce(warning: Warning) {
        val category = categoryOf(warning.spot.kind)
        val sound = settings.sound(category, warning.spot.kind)
        if (sound == Sound.Silent) return
        // Too vague a position to say which road: a quiet chime now, the words if it firms up.
        if (warning.uncertain) return voice.chime()
        // Something in the road close ahead does not wait its turn.
        val urgent = (category == Category.CRASH || category == Category.HAZARD) && warning.distance < 300
        val priority = if (urgent) Priority.Danger else Priority.Warning
        // A report nobody has confirmed gets a quieter alert.
        if (!warning.spot.confirmed || sound == Sound.Chime) voice.chime(priority = priority)
        if (sound != Sound.Voice) return
        val metres = spokenDistance(warning.distance)
        // A comma to the ear where the card has a dot, which an engine may read out.
        val name = spotName(app, warning.spot).replace(" · ", ", ")
        val text = when {
            warning.otherSide && category in Enforcement -> app.getString(R.string.say_other_side, name, metres)
            !warning.spot.confirmed -> app.getString(R.string.say_unconfirmed, name, metres)
            else -> app.getString(R.string.say_ahead, name, metres)
        }
        val limit = limitThere(warning)
        voice.say(
            if (limit == null) text else app.getString(R.string.say_with_limit, text, limit),
            priority, quiet = !warning.spot.confirmed,
        )
    }

    /** "700 metres", or from a kilometre up the nearest half: "2 and a half kilometres". */
    private fun spokenDistance(metres: Double): String {
        if (metres < 950) return app.getString(R.string.say_metres, (metres / 100).roundToInt().coerceAtLeast(1) * 100)
        val words = app.resources.getStringArray(R.array.say_kilometres)
        return words[((metres / 500).roundToInt() - 2).coerceIn(0, words.lastIndex)]
    }

    private fun kilometres(metres: Double) = String.format(Locale.getDefault(), "%.1f", metres / 1000)

    private fun announce(event: SectionEvent) {
        // The result is also shown, for a driver who has the sound off or missed it.
        if (event is SectionEvent.Left && event.average != null) {
            tell(if (event.over) R.string.section_left_over else R.string.section_left_within)
        }
        val sound = settings.sound(Category.CAMERA)
        if (sound == Sound.Silent) return
        val text = when (event) {
            is SectionEvent.Entered -> {
                voice.chime()
                event.limit?.let { app.getString(R.string.say_section, kilometres(event.length), it.toInt()) }
                    ?: app.getString(R.string.say_section_no_limit, kilometres(event.length))
            }
            is SectionEvent.Fast -> return voice.chime()
            is SectionEvent.TooFast ->
                app.getString(R.string.say_section_slow, event.advise?.toInt() ?: 0, kilometres(event.left))
            is SectionEvent.Unrecoverable -> app.getString(R.string.say_section_lost)
            // Without the whole section's average there is no verdict to give.
            is SectionEvent.NearEnd -> event.average?.toInt()?.let {
                if (event.over) app.getString(R.string.say_section_near_over, it) else app.getString(R.string.say_section_near)
            } ?: app.getString(R.string.say_section_near_unknown)
            is SectionEvent.Left -> event.average?.toInt()?.let {
                app.getString(if (event.over) R.string.say_section_over else R.string.say_section_ok, it)
            } ?: app.getString(R.string.say_section_end)
        }
        if (sound == Sound.Voice) voice.say(text, Priority.Warning) else voice.chime()
    }

    private fun confirm(spot: Spot) {
        // Answering takes a hand off the handlebar.
        if (Rider.on) return
        ask = spot
        asking?.cancel()
        asking = scope.launch {
            delay(ASK_MS)
            ask = null
            // No answer: of an unconfirmed report that is worth something, if the driver lets it be told.
            if (settings.tellPassed && !spot.confirmed && pluginOf(spot.id) == null && canDisagree(spot)) {
                try {
                    community.passed(spot.id, area.days[spot.id])
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    Log.w("unoMaps", "pass not told", failed)
                }
            }
        }
    }

    fun tell(what: Int) {
        notice = what
        scope.launch {
            delay(3_000)
            notice = null
        }
    }

    /** Sends and says how it went. */
    private fun send(done: Int = R.string.report_thanks, what: suspend () -> Unit) {
        scope.launch {
            try {
                what()
                tell(done)
                fix?.let { refresh(it.point) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "not sent", failed)
                tell(R.string.report_failed)
            }
        }
    }

    fun answer(stillThere: Boolean) {
        val spot = ask ?: return
        ask = null
        val day = area.days[spot.id]
        send {
            if (pluginOf(spot.id) != null) plugins.vote(spot.id, stillThere)
            else community.vote(spot.id, spot.kind, stillThere, day)
        }
    }

    /** What the speed pill shows: the next thing from far off, until it is near enough to be warned of. */
    val far: Warning? get() = coming.takeIf { warning == null }

    /** Only a driver's report can be voted gone: nothing takes away what comes from the map. */
    fun canDisagree(spot: Spot) =
        if (pluginOf(spot.id) != null) plugins.takesVotes(spot.id) else !spot.id.startsWith('n')

    /** `at` is the fix from when the driver reached for the button. */
    fun report(kind: Kind, at: Fix, otherSide: Boolean, brand: CarBrand? = null, limit: Int? = null) {
        // Onto the road: GPS strays to the side, and a report off its road can be taken for one on the next.
        val back = movedBack(at.point.geo(), at.course, at.speed.kmh())
        val moved = snapToRoad(Point(back.lat, back.lon), at.route ?: at.line).geo()
        val road = at.road?.let(::roadKey)
        val bearing = if (otherSide) (at.course + 180) % 360 else at.course
        val there = area.spots.firstOrNull { sameEventSpot(it, kind, moved, bearing, road) }
        // Tapping again about one's own report adds nothing.
        if (there != null && community.mine(there.id)) return tell(R.string.report_thanks)
        // Map errors are for the node's operator alone.
        if (kind !in mapErrors) plugins.report(kind.wire(), Point(moved.lat, moved.lon), bearing)
        // The node counts a camera reported beside one from the map (ids "n…") towards that one: say so.
        val known = kind == Kind.SPEED_CAMERA && area.spots.any {
            it.id.startsWith('n') && it.kind == "camera" &&
                distanceMetres(Point(it.at.lat, it.at.lon), Point(moved.lat, moved.lon)) <= SAME_CAMERA &&
                it.bearing?.let { b -> abs((b - bearing + 540) % 360 - 180) <= 60 } != false
        }
        send(if (known) R.string.report_camera_known else R.string.report_thanks) {
            // A yes says nothing of the make, so a report goes instead where it adds one.
            val adds = brand != null && there?.kind == kind.wire() && there.brand == null
            if (there != null && !adds) {
                community.vote(there.id, there.kind, true, area.days[there.id])
            } else {
                community.report(kind, Point(moved.lat, moved.lon), bearing, road, at.motorway, at.accuracy, brand, limit)
            }
            community.events.add(kind.wire())
        }
    }

    /** Swiped away: not shown or sounded again this drive, and nothing is sent. */
    fun skip(spot: Spot) {
        alerts.mute(spot.id)
        warning = next
        next = null
    }

    /** The fix to report from: the present one if good, else the last good one if only a moment old. */
    private var wrongAt = 0L
    private var wrongKmh: Int? = null

    /** Where the car was when the driver said the limit is wrong, while they pick the right one. */
    var limitAt by mutableStateOf<Fix?>(null)
        private set

    /** The limit sign was tapped. Nothing is sent until a limit is picked. */
    fun wrongLimit(at: Fix? = current()) {
        limitAt = at ?: return tell(R.string.report_no_gps)
    }

    /** `kmh` is what the sign on the road reads; null where the driver cannot say. The same once a minute at most. */
    fun pickLimit(kmh: Int?) {
        val at = limitAt ?: return
        limitAt = null
        val now = SystemClock.elapsedRealtime()
        // Another number so soon is the driver putting a wrong tap right, and goes too.
        if (now - wrongAt < 60_000 && kmh == wrongKmh) return tell(R.string.report_thanks)
        wrongAt = now
        wrongKmh = kmh
        report(Kind.WRONG_LIMIT, at, otherSide = false, limit = kmh)
    }

    fun dropLimit() {
        limitAt = null
    }

    fun current(): Fix? = good?.takeIf { System.currentTimeMillis() - it.second < 10_000 }?.first

    /** A report was wanted while the position is too poor to place one. */
    fun tooWeak() = tell(R.string.report_no_gps)
}
