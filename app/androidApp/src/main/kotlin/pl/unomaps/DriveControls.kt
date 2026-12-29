package pl.unomaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How tall the line at the bottom of the driving screens is; no part of it is smaller than a finger needs. */
val DriveLineHeight = 52.dp
val StripGap = 2.dp
val ReportWidth = 64.dp

/** How far the zoom chosen while driving may be from the usual one: from a whole region to a single junction. */
fun drivingZoom(zoom: Double, by: Double): Double = (zoom + by).coerceIn(-7.0, 3.0)

/**
 * The bottom line of the driving screens: the road's name, and beside it everything there is to tap, in one strip, so
 * that nothing stands over the map.
 */
@Composable
fun DriveLine(navigator: Navigator, road: String?, modifier: Modifier = Modifier, onZoom: (Double) -> Unit) {
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        // After the button for the map's credits, which belongs to the map and is drawn with it.
        Box(Modifier.weight(1f).padding(start = 28.dp)) {
            val sign = navigator.roadSign
            // The fallback texts given for `road` are not the name of a road.
            if (sign != null && road == navigator.roadName) RoadPlate(sign) else road?.let { RoadName(it) }
        }
        Row(Modifier.shadow(6.dp, CircleShape), Arrangement.spacedBy(StripGap)) {
            CogButton(navigator, onZoom)
            ReportButton(navigator.watcher)
        }
    }
}

/** One button of a strip. `colour`: none for the glass of the menus. The strip casts one shadow, so its parts cast none. */
@Composable
fun PartSurface(
    width: Dp, shape: Shape, colour: Color?, ink: Color, onClick: () -> Unit, height: Dp = DriveLineHeight,
    content: @Composable BoxScope.() -> Unit,
) {
    val size = Modifier.size(width, height)
    Surface(
        onClick, if (colour == null) size.glass(shape, 0.dp) else size,
        shape = shape, color = colour ?: Color.Transparent, contentColor = ink,
    ) {
        Box(contentAlignment = Alignment.Center, content = content)
    }
}
