package pl.unomaps

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

// What lies on the map. By day its shadow sets it off. On a dark map no shadow is seen, so it is much lighter than
// the map and has light caught along its edge.

internal val ColorScheme.dark: Boolean get() = surface.luminance() < 0.5f

/** A card on the map. A motorcycle's stays black: its contrast is in the edge. */
val ColorScheme.onMap: Color get() = if (dark && !Rider.on) surfaceContainerHighest else surfaceContainerLowest

/** The strip along the bottom of such a card, and what else is set off on it. */
val ColorScheme.onMapStrip: Color get() = if (dark) lerp(surfaceContainerHighest, Color.White, 0.1f) else surfaceContainerHigh

/** How thick the glass is of what has more to read on it than a button. */
internal const val THICK = 0.78f

/** The light along the upper edge, the same on glass and on a card. */
internal val DarkRim = listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))

/** The edge of a card on the map; none by day. */
@Composable
fun mapRim(): BorderStroke? = when {
    !MaterialTheme.colorScheme.dark -> null
    Rider.on -> BorderStroke(1.dp, Color.White)
    else -> BorderStroke(1.dp, Brush.verticalGradient(DarkRim))
}
