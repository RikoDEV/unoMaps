package pl.unomaps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.location.LocationManager
import android.text.SpannableString
import android.text.Spanned
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.Route
import uniffi.ferrostar.TripState
import uniffi.ferrostar.VisualInstructionContent
import uniffi.unomaps_core.CarBrand
import uniffi.unomaps_core.Kind
import uniffi.unomaps_core.Spot

/** What the screens of one car session share. */
class CarDrive(val navigator: Navigator, val view: CarView) {
    /** The host asked the drives to run by themselves, to check the app without a car. */
    var autoDrive = false
}

private fun CarContext.icon(resource: Int) = CarIcon.Builder(IconCompat.createWithResource(this, resource)).build()

fun CarContext.action(resource: Int, onClick: () -> Unit) =
    Action.Builder().setIcon(icon(resource)).setOnClickListener(onClick).build()

fun CarContext.located() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Car API 5 can be asked to leave a button up; without that the car hides it a few seconds after the last touch. */
private fun CarContext.staying(action: Action): Action =
    if (carAppApiLevel >= 5) Action.Builder(action).setFlags(Action.FLAG_IS_PERSISTENT).build() else action

/** How many rows or tiles this car takes. */
private fun CarContext.limit(type: Int, otherwise: Int) =
    if (carAppApiLevel >= 2) getCarService(ConstraintManager::class.java).getContentLimit(type) else otherwise

fun carDistance(metres: Double): Distance = when {
    metres < 1_000 -> Distance.create((metres / 10).roundToInt() * 10.0, Distance.UNIT_METERS)
    metres < 10_000 -> Distance.create(metres / 1_000, Distance.UNIT_KILOMETERS_P1)
    else -> Distance.create(metres / 1_000, Distance.UNIT_KILOMETERS)
}

fun estimate(metres: Double, seconds: Double): TravelEstimate = TravelEstimate.Builder(
    carDistance(metres),
    DateTimeWithZone.create(System.currentTimeMillis() + (seconds * 1000).toLong(), TimeZone.getDefault()),
).setRemainingTimeSeconds(seconds.toLong()).build()

private fun maneuver(next: VisualInstructionContent, exit: Int?): Maneuver {
    val type = maneuverType(next.maneuverType, next.maneuverModifier, exit)
    val maneuver = Maneuver.Builder(type).setIcon(turnIcon(turnAngle(next.maneuverModifier?.name)))
    if (type == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) exit?.let(maneuver::setRoundaboutExitNumber)
    return maneuver.build()
}

/** How soon after a turn the one behind it has to come to be shown with it, in metres. */
private const val SOON = 400.0

/** The manoeuvre after the next, where it follows so closely that the driver has to be ready for it. */
private fun stepAfter(trip: TripState.Navigating): Step? {
    if (trip.visualInstruction?.primaryContent?.maneuverType == ManeuverType.ARRIVE) return null
    val between = trip.remainingSteps.getOrNull(1)?.takeIf { it.distance <= SOON } ?: return null
    val then = between.visualInstructions.firstOrNull()?.primaryContent ?: return null
    return Step.Builder(then.text)
        .setManeuver(maneuver(then, trip.remainingSteps.getOrNull(2)?.roundaboutExitNumber?.toInt()))
        .build()
}

/** The turn banner and the time of arrival, on the main screen and on the cluster alike. */
fun NavigationTemplate.Builder.guidance(context: Context, navigator: Navigator) = apply {
    val trip = navigator.state.tripState as? TripState.Navigating
    if (!navigator.driving || trip == null) return@apply
    if (navigator.rerouting) {
        setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
        return@apply
    }
    carStep(context, navigator)?.let { step ->
        val info = RoutingInfo.Builder().setCurrentStep(step, carDistance(trip.progress.distanceToNextManeuver))
        stepAfter(trip)?.let(info::setNextStep)
        setNavigationInfo(info.build())
    }
    setDestinationTravelEstimate(
        estimate(trip.progress.distanceRemaining, trip.progress.durationRemaining + navigator.routeWatch.delayAhead),
    )
}

/** The next manoeuvre as the car shows it, or null before the router has given one. */
fun carStep(context: Context, navigator: Navigator): Step? {
    val trip = navigator.state.tripState as? TripState.Navigating ?: return null
    val next = trip.visualInstruction?.primaryContent ?: return null
    val exit = trip.remainingSteps.getOrNull(1)?.roundaboutExitNumber?.toInt()
    val turn = navigator.turn
    val away = trip.progress.distanceToNextManeuver
    val due = turn != null && away <= laneDistance(turn, navigator.speed)
    val lanes = turn?.lanes?.takeIf { due && it.size >= 2 && !it.all(Lane::good) }.orEmpty()
    // The road signs' words, when close enough for them to matter.
    val sign = listOfNotNull(turn?.exit?.takeIf { due }?.let { context.getString(R.string.exit_number, it) },
        turn?.roads?.takeIf { due }, turn?.places?.takeIf { due }).joinToString(" · ")
    return Step.Builder(listOf(next.text, sign).filter { it.isNotBlank() }.joinToString("\n"))
        .setManeuver(maneuver(next, exit))
        .apply {
            if (lanes.isNotEmpty()) {
                lanes.forEach { addLane(carLane(it)) }
                setLanesImage(lanesIcon(lanes))
            }
        }
        .build()
}

/** The map, what is coming, and the few things to press. */
class DriveScreen(car: CarContext, private val drive: CarDrive) : Screen(car) {
    private val navigator get() = drive.navigator

    override fun onGetTemplate(): Template {
        if (!carContext.located()) return askForLocation()
        val watcher = navigator.watcher
        val warned = watcher.warning?.spot
        val actions = mutableListOf<Action>()
        if (navigator.driving) actions += carContext.action(R.drawable.ic_close) { navigator.leave() }
        val report = carContext.action(R.drawable.ic_report) {
            // The position is taken now, not when the kind is chosen.
            val at = watcher.current()
            if (at == null) toast(R.string.report_no_gps) else screenManager.push(ReportScreen(carContext, drive, at))
        }
        fun named(label: Int, act: () -> Unit) =
            Action.Builder().setTitle(carContext.getString(label)).setOnClickListener(act).build()
        if (warned != null) {
            actions += report
            // What a swipe does on the phone.
            actions += named(R.string.car_hide) { watcher.skip(warned) }
        } else {
            if (!navigator.driving) {
                actions += carContext.action(R.drawable.ic_search) { screenManager.push(SearchScreen(carContext, drive)) }
                actions += carContext.action(R.drawable.ic_saved) { screenManager.push(PlacesScreen(carContext, drive)) }
            }
            actions += report
            actions += carContext.action(navigator.sound.icon) {
                val modes = SoundMode.entries
                navigator.choose(modes[(navigator.sound.ordinal + 1) % modes.size])
                toast(navigator.sound.label)
                invalidate()
            }
        }
        // Four is what the car takes; the ones that matter most come first.
        val strip = ActionStrip.Builder()
        actions.take(4).forEach { strip.addAction(carContext.staying(it)) }
        val template = NavigationTemplate.Builder().setActionStrip(strip.build())
        if (carContext.carAppApiLevel >= 2) {
            val onMap = ActionStrip.Builder()
            listOf(
                Action.PAN,
                carContext.action(R.drawable.ic_car_zoom_in) { drive.view.zoomBy(1.0) },
                carContext.action(R.drawable.ic_car_zoom_out) { drive.view.zoomBy(-1.0) },
                carContext.action(R.drawable.ic_my_location) { drive.view.recentre() },
            ).forEach { onMap.addAction(carContext.staying(it)) }
            template.setMapActionStrip(onMap.build())
        }
        return template.guidance(carContext, navigator).build()
    }

    private fun toast(text: Int) = CarToast.makeText(carContext, carContext.getString(text), CarToast.LENGTH_SHORT).show()

    /** Asked on the car's screen, so that the phone can stay where it is. */
    private fun askForLocation(): Template = MessageTemplate.Builder(carContext.getString(R.string.car_location))
        .setTitle("unoMaps")
        .setHeaderAction(Action.APP_ICON)
        .addAction(
            Action.Builder().setTitle(carContext.getString(R.string.allow))
                .setBackgroundColor(CarColor.PRIMARY)
                .setOnClickListener {
                    carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION)) { _, _ -> invalidate() }
                }
                .build(),
        )
        .build()
}

/** Where the car is, for searching near it. */
@SuppressLint("MissingPermission")
private fun CarContext.position(navigator: Navigator): Point {
    navigator.here?.let { return Point(it.lat, it.lon) }
    (navigator.state.tripState as? TripState.Navigating)?.snappedUserLocation?.coordinates
        ?.let { return Point(it.lat, it.lng) }
    val manager = getSystemService(LocationManager::class.java)
    val last = if (located()) manager.getProviders(true).firstNotNullOfOrNull { manager.getLastKnownLocation(it) } else null
    return last?.let { Point(it.latitude, it.longitude) } ?: Point(52.23, 21.01)
}

private fun CarContext.stored(key: String) =
    placesFromJson(getSharedPreferences("settings", Context.MODE_PRIVATE).getString(key, "[]")!!)

/** Takes a place to the routes to it, and keeps it among the recent ones. */
fun Screen.goTo(drive: CarDrive, place: Place) {
    val prefs = carContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    prefs.edit().putString("recent", placesToJson(remember(carContext.stored("recent"), place, limit = 8))).apply()
    drive.navigator.plan(place, null)
    screenManager.popToRoot()
    screenManager.push(PreviewScreen(carContext, drive))
}

private fun Screen.placeRow(drive: CarDrive, place: Place, from: Point): Row {
    val away = SpannableString(" ").apply {
        setSpan(DistanceSpan.create(carDistance(distanceMetres(from, place.point))), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }
    val detail = SpannableString.valueOf(
        android.text.TextUtils.concat(away, if (place.detail.isBlank()) "" else " · ${place.detail}"),
    )
    return Row.Builder().setTitle(place.name).addText(detail).setOnClickListener { goTo(drive, place) }.build()
}

/** `words` are looked for at once: they were said, not typed. */
class SearchScreen(car: CarContext, private val drive: CarDrive, private val words: String? = null) : Screen(car) {
    private var results = emptyList<Place>()
    private var loading = false
    private var job: Job? = null

    init {
        words?.let { search(it, 0) }
    }

    private fun search(typed: String, wait: Long) {
        job?.cancel()
        if (typed.trim().length < 3) return
        job = lifecycleScope.launch {
            // Waits for a pause in typing, so the search server sees one request, not one per letter.
            delay(wait)
            loading = true
            invalidate()
            try {
                results = PlaceApi.search(typed.trim(), carContext.position(drive.navigator))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "search failed", failed)
                results = emptyList()
            }
            loading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val template = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) = search(searchText, 600)
            override fun onSearchSubmitted(searchText: String) = search(searchText, 0)
        }).setHeaderAction(Action.BACK).setSearchHint(carContext.getString(R.string.search_hint))
        words?.let { template.setInitialSearchText(it).setShowKeyboardByDefault(false) }
        if (loading) return template.setLoading(true).build()
        val from = carContext.position(drive.navigator)
        val items = ItemList.Builder().setNoItemsMessage(carContext.getString(R.string.no_places))
        results.take(carContext.limit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST, 6))
            .forEach { items.addItem(placeRow(drive, it, from)) }
        return template.setItemList(items.build()).build()
    }
}

/** Nearby kinds of place, then saved and recent ones. */
class PlacesScreen(car: CarContext, private val drive: CarDrive) : Screen(car) {
    override fun onGetTemplate(): Template {
        val from = carContext.position(drive.navigator)
        var room = carContext.limit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST, 6) - 1
        val template = ListTemplate.Builder().setTitle(carContext.getString(R.string.car_places)).setHeaderAction(Action.BACK)
        val nearby = ItemList.Builder().addItem(
            Row.Builder().setTitle(carContext.getString(R.string.car_nearby)).setBrowsable(true)
                .setImage(carContext.icon(R.drawable.ic_search), Row.IMAGE_TYPE_ICON)
                .setOnClickListener { screenManager.push(CategoriesScreen(carContext, drive)) }
                .build(),
        )
        template.addSectionedList(SectionedItemList.create(nearby.build(), carContext.getString(R.string.car_around)))
        for ((key, title) in listOf("saved" to R.string.category_saved, "recent" to R.string.recent)) {
            val places = carContext.stored(key).sortedBy { if (key == "saved") distanceMetres(from, it.point) else 0.0 }
                .take(room)
            if (places.isEmpty()) continue
            room -= places.size
            val list = ItemList.Builder()
            places.forEach { list.addItem(placeRow(drive, it, from)) }
            template.addSectionedList(SectionedItemList.create(list.build(), carContext.getString(title)))
        }
        return template.build()
    }
}

class CategoriesScreen(car: CarContext, private val drive: CarDrive) : Screen(car) {
    override fun onGetTemplate(): Template {
        val items = ItemList.Builder()
        Category.entries.filter { !it.truck || drive.navigator.trucks.driving }.sortedByDescending { it.truck }
            .take(carContext.limit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID, 6)).forEach { category ->
            items.addItem(
                GridItem.Builder().setTitle(carContext.getString(category.label))
                    .setImage(carContext.icon(category.icon), GridItem.IMAGE_TYPE_ICON)
                    .setOnClickListener { screenManager.push(NearbyScreen(carContext, drive, category)) }
                    .build(),
            )
        }
        return GridTemplate.Builder().setTitle(carContext.getString(R.string.car_nearby)).setHeaderAction(Action.BACK)
            .setSingleList(items.build()).build()
    }
}

class NearbyScreen(car: CarContext, private val drive: CarDrive, private val category: Category) : Screen(car) {
    private var found: List<Place>? = null
    private var message = R.string.nothing_nearby

    init {
        lifecycleScope.launch {
            found = try {
                PlaceApi.nearby(category, carContext.position(drive.navigator), carContext.getString(category.label))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "nearby failed", failed)
                message = R.string.server_unreachable
                emptyList()
            }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val template = ListTemplate.Builder().setTitle(carContext.getString(category.label)).setHeaderAction(Action.BACK)
        val places = found ?: return template.setLoading(true).build()
        val from = carContext.position(drive.navigator)
        val items = ItemList.Builder().setNoItemsMessage(carContext.getString(message))
        places.take(carContext.limit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST, 6))
            .forEach { items.addItem(placeRow(drive, it, from)) }
        return template.setSingleList(items.build()).build()
    }
}

/** The routes to the place chosen, on the map beside the list, and the button to set off. */
class PreviewScreen(car: CarContext, private val drive: CarDrive) : Screen(car) {
    private val navigator get() = drive.navigator

    init {
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            // Backed out of without setting off.
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                if (!navigator.driving) navigator.cancel()
            }
        })
    }

    private fun row(route: Route): Row {
        val name = mainRoad(route.steps.map { it.roadName to it.distance })
        val text = SpannableString("  ·  ").apply {
            val seconds = route.steps.sumOf { it.duration }.toLong()
            setSpan(DurationSpan.create(seconds), 0, 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            setSpan(DistanceSpan.create(carDistance(route.distance)), 4, 5, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        }
        return Row.Builder().setTitle(name ?: navigator.destination?.name ?: " ").addText(text).build()
    }

    private fun setOff() {
        navigator.start(drive.autoDrive)
        drive.view.recentre()
        screenManager.popToRoot()
    }

    private fun offered(routes: List<Route>): ItemList {
        val items = ItemList.Builder()
        routes.forEach { items.addItem(row(it)) }
        items.setSelectedIndex(navigator.chosen.coerceIn(0, routes.lastIndex))
        items.setOnSelectedListener { navigator.choose(it) }
        return items.build()
    }

    override fun onGetTemplate(): Template {
        val title = navigator.destination?.name ?: carContext.getString(R.string.drive_mode)
        val routes = navigator.routes.take(3)
        if (!navigator.loading && routes.isEmpty()) {
            return MessageTemplate.Builder(carContext.getString(navigator.failed ?: R.string.no_route))
                .setTitle(title).setHeaderAction(Action.BACK).build()
        }
        return if (carContext.carAppApiLevel >= 7) besideMap(title, routes) else preview(title, routes)
    }

    private fun besideMap(title: String, routes: List<Route>): Template {
        val list = ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK).build())
        val template = MapWithContentTemplate.Builder()
        if (routes.isEmpty()) return template.setContentTemplate(list.setLoading(true).build()).build()
        // Over the map: the list's own button would lie on the mark of the route chosen.
        val start = Action.Builder().setTitle(carContext.getString(R.string.start))
            .setIcon(carContext.icon(R.drawable.ic_navigation)).setBackgroundColor(CarColor.PRIMARY)
            .setFlags(Action.FLAG_PRIMARY).setOnClickListener(::setOff).build()
        return template.setContentTemplate(list.setSingleList(offered(routes)).build())
            .setActionStrip(ActionStrip.Builder().addAction(start).build()).build()
    }

    /** For cars that do not know the template above. */
    @Suppress("DEPRECATION")
    private fun preview(title: String, routes: List<Route>): Template {
        val template = RoutePreviewNavigationTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK)
        if (routes.isEmpty()) return template.setLoading(true).build()
        return template
            .setItemList(offered(routes))
            .setNavigateAction(
                Action.Builder().setTitle(carContext.getString(R.string.start)).setOnClickListener(::setOff).build(),
            )
            .build()
    }
}

/** A kind's glyph in white on its category's colour, as the phone's buttons are. */
private fun CarContext.badge(glyph: Int, colour: Int): CarIcon {
    val size = 128
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    canvas.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour })
    getDrawable(glyph)!!.mutate().apply {
        setTint(android.graphics.Color.WHITE)
        setBounds(size / 5, size / 5, size * 4 / 5, size * 4 / 5)
        draw(canvas)
    }
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
}

private class Choice(val label: Int, val glyph: Int, val colour: Int, val act: () -> Unit)

private fun Screen.grid(title: Int, choices: List<Choice>): Template {
    val items = ItemList.Builder()
    choices.take(carContext.limit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID, 6)).forEach { choice ->
        items.addItem(
            GridItem.Builder().setTitle(carContext.getString(choice.label))
                .setImage(carContext.badge(choice.glyph, choice.colour), GridItem.IMAGE_TYPE_LARGE)
                .setOnClickListener(choice.act)
                .build(),
        )
    }
    return GridTemplate.Builder().setTitle(carContext.getString(title)).setHeaderAction(Action.BACK)
        .setSingleList(items.build()).build()
}

/** Two taps: the button, then what it is. Kinds with no usual case ask once more. */
class ReportScreen(car: CarContext, private val drive: CarDrive, private val at: Fix) : Screen(car) {
    private fun send(kind: Kind, otherSide: Boolean = false, brand: CarBrand? = null) {
        drive.navigator.watcher.report(kind, at, otherSide, brand)
        screenManager.popToRoot()
    }

    override fun onGetTemplate(): Template {
        // The order of how often each is wanted: a car that shows few tiles cuts from the end.
        val order = listOf(
            ReportGroup.Police, ReportGroup.Camera, ReportGroup.Crash, ReportGroup.Traffic, ReportGroup.Hazard,
            ReportGroup.Police, ReportGroup.Closure, ReportGroup.Other,
        ).let { if (drive.navigator.watcher.truck) it.dropLast(1) + ReportGroup.Truck + it.last() else it }
        return grid(
            R.string.report_title,
            order.mapIndexed { i, group ->
                val opposite = i == 5
                Choice(
                    if (opposite) R.string.car_police_opposite else group.label,
                    group.glyph, badgeColour(group.category).toArgb(),
                ) {
                    val usual = group.usual
                    if (usual != null) send(usual, opposite)
                    else screenManager.push(VariantsScreen(carContext, group, ::send))
                }
            },
        )
    }
}

class VariantsScreen(
    car: CarContext, private val group: ReportGroup, private val send: (Kind, Boolean, CarBrand?) -> Unit,
) : Screen(car) {
    override fun onGetTemplate(): Template = grid(
        group.label,
        group.kinds.map { kind ->
            val plain = kind == Kind.WRONG_LIMIT || kind == Kind.MISSING_ROAD
            Choice(
                kindLabel(kind.wire()), kindGlyph(kind.wire()),
                badgeColour(if (plain) null else kind.category()).toArgb(),
            ) {
                if (kind == Kind.POLICE_UNMARKED) screenManager.push(BrandScreen(carContext, send)) else send(kind, false, null)
            }
        },
    )
}

/** The make of an unmarked car: the five seen most, or none, as many as a car's grid is sure to take. */
class BrandScreen(car: CarContext, private val send: (Kind, Boolean, CarBrand?) -> Unit) : Screen(car) {
    override fun onGetTemplate(): Template = grid(
        R.string.report_brand,
        (CarBrand.entries.take(5) + null).map { brand ->
            Choice(
                brand?.let(::brandLabel) ?: R.string.report_brand_unknown, R.drawable.ic_g_police_unmarked,
                badgeColour(uniffi.unomaps_core.Category.POLICE).toArgb(),
            ) { send(Kind.POLICE_UNMARKED, false, brand) }
        },
    )
}

/** Whether there is a turn to look out for in the next moments. */
fun Navigator.turnClose(): Boolean =
    driving && ((state.tripState as? TripState.Navigating)?.progress?.distanceToNextManeuver ?: 0.0) < SOON

/**
 * "Still there?" in cars that have no alerts: a panel beside the map, which goes by itself with the question. Not
 * buttons on the map, as the car hides those while the driver leaves the screen alone.
 */
class AskScreen(car: CarContext, private val watcher: Watcher, private val spot: Spot) : Screen(car) {
    // What replaces it is only for newer cars, and those have alerts.
    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        fun answer(label: Int, glyph: Int, there: Boolean) = Row.Builder().setTitle(carContext.getString(label))
            .setImage(carContext.icon(glyph), Row.IMAGE_TYPE_ICON).setBrowsable(true)
            .setOnClickListener { if (watcher.ask?.id == spot.id) watcher.answer(there) }.build()
        val answers = ItemList.Builder()
            .addItem(answer(R.string.there_yes, R.drawable.ic_thumb_up, true))
            .addItem(answer(R.string.there_gone, R.drawable.ic_thumb_down, false)).build()
        return PlaceListNavigationTemplate.Builder()
            .setTitle("${carContext.getString(R.string.still_there)} ${spotName(carContext, spot)}")
            .setHeaderAction(Action.BACK).setItemList(answers).build()
    }
}

/** Whether this car can ask "still there?" over the map; where not, [AskScreen] does. */
fun CarContext.asks() = carAppApiLevel >= 5

/** The text shown in the car when asking whether a report is still there. */
fun CarContext.askTitle(): CarText = CarText.create(getString(R.string.still_there))
