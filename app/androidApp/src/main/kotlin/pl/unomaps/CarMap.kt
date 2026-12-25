package pl.unomaps

import android.app.Presentation
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.log2
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import uniffi.ferrostar.TripState
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.cellsAlong

/** What the car's controls ask of its map. */
class CarView {
    /** The camera goes with the car until the driver moves the map. */
    var following by mutableStateOf(true)
    /** Added to the driving zoom by the buttons and by pinching. */
    var zoom by mutableDoubleStateOf(0.0)
    var night by mutableStateOf(false)
    /** The part of the surface the car's own panels leave free, in pixels. */
    var area by mutableStateOf<Rect?>(null)
    var width by mutableIntStateOf(0)
    var height by mutableIntStateOf(0)
    internal var map: MapState? = null

    fun recentre() {
        following = true
        zoom = 0.0
    }

    fun zoomBy(by: Double) {
        zoom = (zoom + by).coerceIn(-7.0, 3.0)
        if (!following) map?.let { it.setCameraPosition(it.cameraPosition.copy(zoom = (it.cameraPosition.zoom + by))) }
    }
}

/** Compose wants an owner for its lifecycle and saved state, which a window outside any activity does not bring. */
private class Owner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    init {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun end() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/**
 * Draws the map on the car's screen: a display of our own backed by the surface the car gives, showing the same map
 * layers as the phone. Only the map and what concerns the drive go there; turns and buttons are the car's to draw.
 */
class CarMap(private val car: CarContext, private val navigator: Navigator, val view: CarView) : SurfaceCallback {
    private var display: VirtualDisplay? = null
    private var window: Presentation? = null
    private var owner: Owner? = null

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val surface = container.surface ?: return
        release()
        view.width = container.width
        view.height = container.height
        val virtual = car.getSystemService(DisplayManager::class.java).createVirtualDisplay(
            "unomaps-map", container.width, container.height, container.dpi, surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        display = virtual
        val presentation = Presentation(car, virtual.display)
        val its = Owner()
        val content = ComposeView(presentation.context)
        presentation.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(its)
            it.setViewTreeSavedStateRegistryOwner(its)
        }
        content.setContent { AppTheme(view.night) { CarMapContent(navigator, view) } }
        presentation.setContentView(content)
        try {
            presentation.show()
        } catch (refused: android.view.WindowManager.InvalidDisplayException) {
            Log.w("unoMaps", "the car's screen went before the map was on it", refused)
            return
        }
        window = presentation
        owner = its
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        view.area = Rect(visibleArea)
    }

    override fun onStableAreaChanged(stableArea: Rect) = Unit

    override fun onSurfaceDestroyed(container: SurfaceContainer) = release()

    override fun onScroll(distanceX: Float, distanceY: Float) {
        val map = view.map ?: return
        val viewport = map.viewport ?: return
        // Pixels of the car's screen, which need not be as dense as the phone's.
        val dpi = (window?.context?.resources ?: car.resources).displayMetrics.density
        view.following = false
        val at = viewport.screenLocationFromPosition(map.cameraPosition.center) ?: return
        val moved = DpOffset(at.x + (distanceX / dpi).dp, at.y + (distanceY / dpi).dp)
        val centre = viewport.positionFromScreenLocation(moved) ?: return
        map.setCameraPosition(map.cameraPosition.copy(center = centre))
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        // The car sends 0 or less for a double tap.
        if (scaleFactor > 0) view.zoomBy(log2(scaleFactor.toDouble())) else view.zoomBy(1.0)
    }

    fun release() {
        owner?.end()
        owner = null
        // Dismissing takes the composition, and the map with it.
        window?.dismiss()
        window = null
        display?.release()
        display = null
        view.map = null
    }
}

@Composable
private fun CarMapContent(navigator: Navigator, view: CarView) {
    val density = LocalDensity.current
    val style = rememberStyle(view.night, navigator.look, navigator.buildings, marked = true)
    val destination = navigator.destination
    val trip = navigator.state.tripState as? TripState.Navigating
    val choosing = destination != null && !navigator.driving
    val line = when {
        navigator.driving -> navigator.state.routeGeometry
        else -> navigator.preview?.geometry.orEmpty()
    }
    val alongRoute = remember(line) { cellsAlong(line.map { Geo(it.lat, it.lng) }) }
    val traffic = rememberTraffic(navigator.watcher.community, navigator.showTraffic, { alongRoute }) {
        val here = navigator.here?.let { Point(it.lat, it.lon) }
            ?: trip?.snappedUserLocation?.coordinates?.let { Point(it.lat, it.lng) }
        listOfNotNull(here)
    }
    val pose = remember { mutableStateOf<Pose?>(null) }
    val map = rememberMapState(
        baseStyle = BaseStyle.Json(style),
        initialCameraPosition = CameraPosition(center = Position(longitude = 21.0122, latitude = 52.2297), zoom = 12.0),
    ) {
        BasePlaces(style, view.night)
        if (!choosing && !view.following) CarLayer({ pose.value }, false)
        if (destination != null) {
            RouteContent(
                navigator, navigator.routes.takeIf { choosing }.orEmpty(), line, choosing, destination, traffic,
                small = false, dark = view.night,
            )
        } else {
            TrafficLayers(traffic)
            ReportLayers(navigator.watcher.area)
        }
    }
    view.map = map

    // What the car's panels leave free, as distances from each edge.
    val free = view.area?.takeIf { !it.isEmpty }
    val insets = with(density) {
        DpPadding(
            left = (free?.left ?: 0).toDp(), top = (free?.top ?: 0).toDp(),
            right = (free?.let { view.width - it.right } ?: 0).coerceAtLeast(0).toDp(),
            bottom = (free?.let { view.height - it.bottom } ?: 0).coerceAtLeast(0).toDp(),
        )
    }

    // All the routes on offer, clear of the panel.
    LaunchedEffect(navigator.routes, choosing, free) {
        val geometry = navigator.routes.flatMap { it.geometry }
        if (!choosing || geometry.isEmpty()) return@LaunchedEffect
        map.setCameraPosition(map.cameraPosition.copy(bearing = 0.0, pitch = 0.0, padding = DpPadding.Zero))
        map.level()
        map.animateCameraToBounds(
            BoundingBox(
                southwest = Position(geometry.minOf { it.lng }, geometry.minOf { it.lat }),
                northeast = Position(geometry.maxOf { it.lng }, geometry.maxOf { it.lat }),
            ),
            CameraFit(
                fitPadding = DpPadding(
                    left = insets.left + 40.dp, top = insets.top + 40.dp,
                    right = insets.right + 40.dp, bottom = insets.bottom + 40.dp,
                ),
            ),
        )
    }

    var height by remember { mutableIntStateOf(0) }
    val me = trip?.snappedUserLocation
    val here = navigator.here
    val shown = rememberGlide(
        map,
        if (navigator.driving) me?.coordinates?.lat else here?.lat,
        if (navigator.driving) me?.coordinates?.lng else here?.lon,
        if (navigator.driving) me?.courseOverGround?.degrees?.toDouble() else here?.bearing,
        follow = view.following && !choosing,
        small = false,
        mapHeight = height,
        landscape = true,
        zoom = view.zoom,
        insets = insets, shown = pose,
    ) { if (navigator.driving) line.map { Point(it.lat, it.lng) } else emptyList() }

    Box(Modifier.fillMaxSize().onSizeChanged { height = it.height }) {
        MaplibreMap(modifier = Modifier.fillMaxSize(), state = map, overlay = {})
        if (!choosing && view.following) CarMarker(map, { shown.value }, false)
        Box(
                Modifier.fillMaxSize().padding(
                    start = insets.left, top = insets.top, end = insets.right, bottom = insets.bottom,
                ),
            ) {
                // No buttons on these cards: nothing drawn here can be touched.
                if (!choosing) {
                    DriveCards(
                        navigator.watcher, Modifier.align(Alignment.TopStart).padding(8.dp).width(300.dp), touch = false,
                    ) { SpeedPill(navigator.speed, navigator.limit, navigator.colour, navigator.watcher.far, navigator.overtakingBanned) }
                }
                if (!choosing) Notice(navigator.watcher, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
                // Nothing here can be tapped, so whose map this is stands in words, as its licences ask.
                Surface(
                    Modifier.align(Alignment.BottomStart).padding(4.dp),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Text(
                        mapSources.joinToString("  ") { it.first },
                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
    }
}
