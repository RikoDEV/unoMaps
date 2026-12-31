package pl.unomaps

import androidx.compose.ui.unit.IntOffset
import androidx.compose.runtime.derivedStateOf
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import kotlin.math.abs
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.IconPitchAlignment
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapState
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.Position
import uniffi.unomaps_core.Spot
import kotlinx.coroutines.delay

/** Where the car is drawn. */
data class Pose(val lat: Double, val lon: Double, val bearing: Double) {
    fun towards(to: Pose, t: Float): Pose {
        // The short way round: from 350° to 10° is 20° to the right, not 340° to the left.
        val turn = ((to.bearing - bearing) % 360 + 540) % 360 - 180
        return Pose(lat + (to.lat - lat) * t, lon + (to.lon - lon) * t, (bearing + turn * t + 360) % 360)
    }

    /** Too near `other` for the eye to tell: some two centimetres and a twentieth of a degree. */
    fun looksLike(other: Pose) = abs(lat - other.lat) < 2e-7 && abs(lon - other.lon) < 3e-7 &&
        abs(((other.bearing - bearing) % 360 + 540) % 360 - 180) < 0.05
}

/** What was last heard of the car: where, which way, and how fast in metres a second. */
data class CarNews(val lat: Double, val lon: Double, val bearing: Double?, val speed: Double) {
    /**
     * Whether this says nothing new after `before`: a car that stands has a position that wanders, and drawing the map
     * after it would cost the battery for nothing.
     */
    fun wanders(before: CarNews) = speed <= STANDS && before.speed <= STANDS && bearing == before.bearing &&
        distanceMetres(Point(before.lat, before.lon), Point(lat, lon)) < WANDER_METRES
}

/** No faster than this, in metres a second, a car counts as standing: [Motion] does not carry it on either. */
private const val STANDS = 1.0

private const val WANDER_METRES = 3.0

/**
 * The place `metres` further along the line from where `at` is on it, and the direction of travel there; null if `at`
 * is not on the line. The car is aimed there, where it will be by the next fix, not at the fix it has already left.
 */
fun ahead(line: List<Point>, at: Point, metres: Double): Pair<Point, Double>? {
    // On a flat patch around the car, in metres.
    val east = 111_320.0 * kotlin.math.cos(Math.toRadians(at.lat))
    var best = -1
    var bestOff = 30.0
    var bestPart = 0.0
    for (i in 0 until line.size - 1) {
        val x = (line[i].lon - at.lon) * east
        val y = (line[i].lat - at.lat) * 111_320.0
        val dx = (line[i + 1].lon - line[i].lon) * east
        val dy = (line[i + 1].lat - line[i].lat) * 111_320.0
        val square = dx * dx + dy * dy
        val part = if (square == 0.0) 0.0 else (-(x * dx + y * dy) / square).coerceIn(0.0, 1.0)
        val off = kotlin.math.hypot(x + part * dx, y + part * dy)
        if (off < bestOff) {
            best = i
            bestOff = off
            bestPart = part
        }
    }
    if (best < 0) return null
    var left = metres
    var part = bestPart
    for (i in best until line.size - 1) {
        val length = distanceMetres(line[i], line[i + 1])
        val rest = length * (1 - part)
        if (length > 0 && (left <= rest || i == line.size - 2)) {
            val t = (part + left / length).coerceAtMost(1.0)
            val point = Point(line[i].lat + (line[i + 1].lat - line[i].lat) * t, line[i].lon + (line[i + 1].lon - line[i].lon) * t)
            return point to heading(line[i], line[i + 1])
        }
        left -= rest
        part = 0.0
    }
    return null
}

/**
 * Keeps the car moving between position fixes, and with `follow` moves the camera along every frame, so that nothing
 * jumps: see [Motion]. A null bearing keeps the last one. `speed` is in metres a second.
 */
@Composable
fun rememberGlide(
    map: MapState,
    lat: Double?,
    lon: Double?,
    bearing: Double?,
    speed: Double,
    follow: Boolean,
    small: Boolean,
    mapHeight: Int,
    landscape: Boolean,
    zoom: Double = 0.0,
    insets: DpPadding = DpPadding.Zero,
    /** Where the pose is kept, given by a screen whose map content draws the car too. */
    shown: MutableState<Pose?> = remember { mutableStateOf(null) },
    /** Whether a finger is moving the map: following then waits, or it would take the map out of the hand. */
    held: () -> Boolean = { false },
    along: () -> List<Point> = { emptyList() },
): State<Pose?> {
    val density = LocalDensity.current
    val view = LocalView.current
    val motion = remember { Motion() }
    var fixed by remember { mutableStateOf<CarNews?>(null) }
    val usual = if (small) 15.0 else 17.3
    // Eased on its own: a tap on the zoom must not restart the car's way to its next position.
    val zoomed = remember { Animatable(zoom.toFloat()) }
    LaunchedEffect(zoom, follow) {
        if (follow) zoomed.animateTo(zoom.toFloat(), spring(stiffness = Spring.StiffnessMediumLow)) {
            if (!held()) map.setCameraPosition(map.cameraPosition.copy(zoom = usual + value))
        } else zoomed.snapTo(zoom.toFloat())
    }
    LaunchedEffect(lat, lon, bearing, speed, follow, small, mapHeight, insets) {
        if (lat == null || lon == null) {
            motion.clear()
            fixed = null
            shown.value = null
            return@LaunchedEffect
        }
        // Only news of the car itself: a restart for the screen's sake must not set the car back.
        val news = CarNews(lat, lon, bearing, speed)
        if (fixed?.let { news == it || news.wanders(it) } != true) {
            fixed = news
            val pose = Pose(lat, lon, bearing ?: shown.value?.bearing ?: 0.0)
            motion.fix(pose, speed, along(), SystemClock.elapsedRealtime())
        }
        val since = SystemClock.elapsedRealtime()
        // Pushes the car into the lower part of the screen, to show more road ahead.
        // Lower still in the small window, where the banner and the speed leave little map and it is the road ahead that
        // counts.
        val share = if (small) 0.48f else if (landscape) 0.3f else 0.34f
        val top = with(density) { (mapHeight * share).toDp() }
        // What was drawn last, and when. A car that stands still must not have the map drawn again every frame.
        var drawn: Pose? = null
        var drawnAt = 0L
        // Frames are stamped by a clock that stops while the phone sleeps: this is how far it lags the one used here.
        val lag = since - System.nanoTime() / 1_000_000
        var now = since
        // A car on the move is worth the screen's fastest; a standing one is not, and lets the screen slow down.
        val surface = view.rootView.surface()
        try {
            surface?.askForFastest(speed > STANDS)
            while (true) {
                val pose = motion.at(now) ?: break
                val due = drawn == null || now - drawnAt >= AGAIN_MS || !pose.looksLike(drawn)
                if (due) {
                    drawn = pose
                    drawnAt = now
                    shown.value = pose
                }
                if (due && follow && !held()) {
                    map.setCameraPosition(
                        CameraPosition(
                            center = Position(longitude = pose.lon, latitude = pose.lat),
                            zoom = usual + zoomed.value,
                            bearing = pose.bearing,
                            pitch = if (small) 0.0 else 55.0,
                            padding = DpPadding(
                                left = insets.left, top = top + insets.top, right = insets.right, bottom = insets.bottom,
                            ),
                        ),
                    )
                }
                if (now - since >= SETTLED_MS) break
                // The frame's own time, not the moment this is run: at 120 Hz the difference shows as an uneven pace.
                now = withFrameNanos { it } / 1_000_000 + lag
            }
        } finally {
            surface?.askForFastest(false)
        }
    }
    return shown
}

/**
 * On a screen that can do more than sixty frames a second, asks for them for the map, which Android may otherwise hold
 * at sixty; or, with `wanted` false, takes the asking back and leaves the rate to Android.
 */
private fun SurfaceView.askForFastest(wanted: Boolean) {
    if (Build.VERSION.SDK_INT < 30 || !holder.surface.isValid) return
    val fastest = display?.supportedModes?.maxOf { it.refreshRate } ?: return
    if (fastest > 61f) holder.surface.setFrameRate(if (wanted) fastest else 0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
}

/**
 * A drag or pinch hands the map to the user. `hold` says so at once, before the map itself takes the movement for a
 * drag: a camera set after that would end the drag, and the map would have to be grabbed again.
 */
fun Modifier.onMapDrag(hold: (Boolean) -> Unit, dragged: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val moved = event.changes.maxOf { (it.position - down.position).getDistance() }
                if (moved > viewConfiguration.touchSlop / 2 || event.changes.count { it.pressed } > 1) hold(true)
                if (moved > viewConfiguration.touchSlop * 2) dragged()
            } while (event.changes.any { it.pressed })
        } finally {
            hold(false)
        }
    }
}

/**
 * Whether the car laid over the map is still to be drawn: a little longer than the map is followed, until the one in
 * the map itself has appeared. Without that there would be none at all for a moment.
 */
@Composable
fun outlasting(follow: Boolean): Boolean {
    var still by remember { mutableStateOf(follow) }
    LaunchedEffect(follow) {
        if (!follow) delay(OUTLAST_MS)
        still = follow
    }
    return follow || still
}

/** A car that looks no different is still put in place this often, should something else have moved the map. */
private const val AGAIN_MS = 500L

/** The map needs this long to take in a new layer and to fade its picture in. */
private const val OUTLAST_MS = 500L

/**
 * The car as part of the map, for while the map is in the user's hands: it then moves with the map in the same frame,
 * which the one laid over the map cannot. Call inside the map's content.
 */
@Composable
fun CarLayer(pose: () -> Pose?, small: Boolean) {
    val at = pose() ?: return
    val style = Marker.style
    val colour = Marker.colour
    val painter = remember(style, colour) { CarPainter(style, colour) }
    val width = (if (small) 18.dp else 34.dp) * CAR_ROOM
    val source = rememberGeoJsonSource(
        GeoJsonData.JsonString("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[${at.lon},${at.lat}]}}"),
    )
    SymbolLayer(
        id = "car",
        source = source,
        iconImage = image(painter, DpSize(width, (if (small) 18.dp else 34.dp) * 1.7f * CAR_ROOM)),
        iconSize = interpolate(linear(), zoom(), 11 to const(0.35f), 16 to const(1f)),
        iconRotate = const(at.bearing.toFloat()),
        iconRotationAlignment = const(IconRotationAlignment.Map),
        // Facing the screen, as the one laid over the map does, not lying on its tilted ground.
        iconPitchAlignment = const(IconPitchAlignment.Viewport),
        iconAllowOverlap = const(true),
        iconIgnorePlacement = const(true),
    )
}

/** On its own, so that moving it every frame redraws nothing else. */
@Composable
fun CarMarker(map: MapState, pose: () -> Pose?, small: Boolean) {
    // Read here only to know whether there is a car at all.
    val there by remember(pose) { derivedStateOf { pose() != null } }
    if (!there) return
    val width = if (small) 18.dp else 34.dp
    val height = width * 1.7f
    Car(
        Modifier
            .offset {
                val at = pose() ?: return@offset IntOffset.Zero
                // Moved with the camera too, which may move while the car does not.
                map.cameraPosition
                val screen = map.viewport?.screenLocationFromPosition(Position(longitude = at.lon, latitude = at.lat))
                    ?: return@offset IntOffset(-width.roundToPx() * 4, 0)
                IntOffset((screen.x - width / 2).roundToPx(), (screen.y - height / 2).roundToPx())
            }
            .size(width, height)
            .graphicsLayer { rotationZ = ((pose()?.bearing ?: 0.0) - map.cameraPosition.bearing).toFloat() },
    )
}

/**
 * Takes off what following the car leaves on the camera: its tilt, its turn and the padding that holds the car low.
 * Kept, the padding would push whatever is framed next into the bottom of the map.
 */
fun MapState.level() = setCameraPosition(cameraPosition.copy(pitch = 0.0, bearing = 0.0, padding = DpPadding.Zero))

/**
 * Moves the map, flat and centred, to something the driver asked to see. The camera must have been let go of first: it
 * waits for that to take effect, or the next frame of following would take it back.
 */
suspend fun MapState.lookAt(spot: Spot) {
    repeat(2) { withFrameNanos {} }
    animateCamera(
        CameraUpdate(
            center = Position(longitude = spot.at.lon, latitude = spot.at.lat),
            zoom = 16.0,
            pitch = 0.0,
            padding = DpPadding.Zero,
        ),
    )
}
