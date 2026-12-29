package pl.unomaps

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import org.maplibre.compose.overlay.LocalViewportInsets

val mapSources = listOf(
    "OpenFreeMap" to "https://openfreemap.org",
    "© OpenMapTiles" to "https://openmaptiles.org",
    "© OpenStreetMap" to "https://www.openstreetmap.org/copyright",
)

/** Set once the names have been up long enough to read, so that they do not reappear with every change of screen. */
private var credited = false
private const val READ_MS = 6_000L

/**
 * The data credits the map licences require. The names show for a few seconds and then fold into a small
 * button, which OpenStreetMap's attribution guidelines allow.
 */
@Composable
fun Credits(corner: Boolean = false, folded: Boolean = false, inLine: Boolean = false) {
    // `inLine`: the button is the first thing in the bottom line of a driving screen; the names open above that line.
    // `folded`: a card's small map, which the names would cover much of. The guidelines allow it to start folded.
    var open by remember { mutableStateOf(!credited && !folded) }
    LaunchedEffect(Unit) {
        if (credited || folded) return@LaunchedEffect
        delay(READ_MS)
        credited = true
        open = false
    }
    // `corner`: where nothing is under the button, it goes to the screen's corner, not above what insets the camera.
    val insets = if (corner) PaddingValues() else LocalViewportInsets.current
    Box(
        Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(4.dp),
    ) {
        // Open, they stand clear of the road name in the middle of the bottom edge.
        // In a driving line the button is level with the others there.
        val lift = if (inLine) 12.dp else if (open && !folded) 44.dp else 0.dp
        Row(
            Modifier.align(Alignment.BottomStart).padding(end = 72.dp, bottom = lift),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val label = stringResource(R.string.map_credits)
            Box(
                Modifier.size(36.dp).clickable { open = !open }.semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                        Text("i", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (!inLine) AnimatedVisibility(open) { Names() }
        }
        if (inLine) {
            AnimatedVisibility(open, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = DriveLineHeight + 10.dp)) { Names() }
        }
    }
}

@Composable
private fun Names() {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            buildAnnotatedString {
                mapSources.forEachIndexed { i, (name, url) ->
                    if (i > 0) append("  ")
                    withLink(LinkAnnotation.Url(url)) { append(name) }
                }
            },
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
