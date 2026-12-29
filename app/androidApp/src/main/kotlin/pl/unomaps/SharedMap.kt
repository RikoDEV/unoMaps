package pl.unomaps

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

/**
 * The one map of the app. The screens lie over it and say what goes on it, so that going from one to another loads
 * nothing: the style, the tiles and the camera are simply still there.
 */
class SharedMap {
    lateinit var state: MapState
        internal set

    internal var screen by mutableStateOf("")
    internal var content by mutableStateOf<@Composable () -> Unit>({})
    internal var insets by mutableStateOf(PaddingValues())
    internal var overlay by mutableStateOf<@Composable MapOverlayScope.() -> Unit>({})
    internal var interactions by mutableStateOf<MapInteractions?>(null)
    internal var places by mutableStateOf(true)
    internal var pick by mutableStateOf<((Place) -> Unit)?>(null)
    internal var dragged: () -> Unit = {}
    /** A finger is moving the map. No state: it is asked every frame, and nothing is drawn by it. */
    internal var held = false
}

private val LocalSharedMap = staticCompositionLocalOf<SharedMap> { error("no map behind this screen") }

private val Warsaw = Position(longitude = 21.0122, latitude = 52.2297)

/** Where the map was left, so that it opens there, from the tiles already on the phone. */
private fun lastCamera(context: Context): CameraPosition {
    val prefs = context.getSharedPreferences("map", Context.MODE_PRIVATE)
    val lat = prefs.getFloat("lat", Float.NaN)
    if (lat.isNaN()) return CameraPosition(center = Warsaw, zoom = 12.0)
    return CameraPosition(
        center = Position(longitude = prefs.getFloat("lon", 0f).toDouble(), latitude = lat.toDouble()),
        zoom = prefs.getFloat("zoom", 12f).toDouble(),
    )
}

/** The map, filling the window, with the screens of the app over it. */
@Composable
fun MapBehind(style: String, dark: Boolean, screens: @Composable () -> Unit) {
    val context = LocalContext.current
    val shared = remember { SharedMap() }
    val start = remember { lastCamera(context) }
    val state = rememberMapState(baseStyle = BaseStyle.Json(style), initialCameraPosition = start) {
        // The map's own places stay loaded from one screen to the next.
        if (shared.places) BasePlaces(style, dark, onPick = shared.pick)
        key(shared.screen) { shared.content() }
    }
    shared.state = state
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        val at = state.cameraPosition
        context.getSharedPreferences("map", Context.MODE_PRIVATE).edit()
            .putFloat("lat", at.center.latitude.toFloat()).putFloat("lon", at.center.longitude.toFloat())
            .putFloat("zoom", at.zoom.toFloat()).apply()
    }
    CompositionLocalProvider(LocalSharedMap provides shared) {
        Box(Modifier.fillMaxSize()) {
            val drag = Modifier.fillMaxSize().onMapDrag({ shared.held = it }) { shared.dragged() }
            MaplibreMap(
                modifier = drag,
                state = state,
                viewportInsets = shared.insets,
                interactions = shared.interactions ?: remember { MapInteractions {} },
                overlay = shared.overlay,
            )
            GlassOverMap(screens)
        }
    }
}

/** Puts a screen's own layers on the map. `screen` names it: layers are never carried from one screen to another. */
@Composable
fun onSharedMap(screen: String, content: @Composable () -> Unit): MapState {
    val shared = LocalSharedMap.current
    SideEffect {
        shared.screen = screen
        shared.content = content
    }
    return shared.state
}

/** Whether a finger is moving the map right now. */
@Composable
fun mapHeld(): () -> Boolean {
    val shared = LocalSharedMap.current
    return { shared.held }
}

/** How the map behaves under the screen that is shown: what covers it, what a touch does, what is written on it. */
@Composable
fun MapUnder(
    viewportInsets: PaddingValues,
    overlay: @Composable MapOverlayScope.() -> Unit,
    interactions: MapInteractions? = null,
    /** The shops and stations of the map itself, and what tapping one does. */
    places: Boolean = true,
    onPick: ((Place) -> Unit)? = null,
    /** A drag or pinch, which hands the map to the user. */
    onDrag: () -> Unit = {},
) {
    val shared = LocalSharedMap.current
    SideEffect {
        shared.insets = viewportInsets
        shared.overlay = overlay
        shared.interactions = interactions
        shared.places = places
        shared.pick = onPick
        shared.dragged = onDrag
    }
}
