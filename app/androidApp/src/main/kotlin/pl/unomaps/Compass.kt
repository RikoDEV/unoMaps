package pl.unomaps

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapState

/** Whether a map is turned away from north, or tilted, by enough to be seen. */
fun turned(bearing: Double, pitch: Double) = abs((bearing % 360 + 540) % 360 - 180) > 0.5 || pitch > 0.5

/** Points north while the map is turned or tilted; a press puts the map straight. */
@Composable
fun Compass(map: MapState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val shown by remember(map) { derivedStateOf { map.cameraPosition.let { turned(it.bearing, it.pitch) } } }
    AnimatedVisibility(shown, modifier, enter = fadeIn(), exit = fadeOut()) {
        Surface(
            onClick = { scope.launch { map.animateCamera(CameraUpdate(bearing = 0.0, pitch = 0.0)) } },
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shadowElevation = 3.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_compass), stringResource(R.string.compass),
                    Modifier.size(28.dp).graphicsLayer { rotationZ = -map.cameraPosition.bearing.toFloat() },
                    tint = Color.Unspecified,
                )
            }
        }
    }
}
