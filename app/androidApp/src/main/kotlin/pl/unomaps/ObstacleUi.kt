package pl.unomaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The order they are told in: what may stop the drive before what only concerns it. */
private val Told = listOf("road_closed", "crash", "lane_blocked", "jam", "hazard", "police", "camera")

/** What is reported on a route, counted by kind, and the minutes its jams cost. Nothing for a clear road. */
@Composable
fun ObstacleChips(seen: Obstacles, modifier: Modifier = Modifier) {
    val delay = seen.delay()
    // Traffic alone, with nothing reported, is still worth its minutes.
    if (seen.found.isEmpty() && delay < 60) return
    val counted = seen.found.groupingBy { obstacleGroup(it.heard.kind) }.eachCount()
    // Wrapped, not scrolled: a closure off the edge of the screen is a closure not seen.
    FlowRow(modifier.padding(vertical = 4.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
        if (delay >= 60) {
            Chip(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer) {
                Text(stringResource(R.string.delay, formatDuration(delay)), style = MaterialTheme.typography.labelLarge)
            }
        }
        Told.forEach { group ->
            val count = counted[group] ?: return@forEach
            val grave = group == "road_closed" || group == "crash"
            Chip(
                if (grave) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                if (grave) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
            ) {
                val kind = if (group == "hazard") "object" else group
                Icon(
                    painterResource(kindGlyph(kind)),
                    stringResource(if (group == "hazard") R.string.category_hazards else kindLabel(kind)),
                    Modifier.size(16.dp),
                )
                Text(count.toString(), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun Chip(
    container: androidx.compose.ui.graphics.Color, ink: androidx.compose.ui.graphics.Color,
    content: @Composable () -> Unit,
) {
    Surface(shape = CircleShape, color = container, contentColor = ink) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            Arrangement.spacedBy(4.dp),
            Alignment.CenterVertically,
        ) { content() }
    }
}

/** A quicker way has turned up: one tap takes it, or puts the offer away. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FasterWay(saves: Double, onTake: () -> Unit, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Button(onTake, ButtonDefaults.shapes(), Modifier.weight(1f).heightIn(min = 44.dp)) {
            Icon(painterResource(R.drawable.ic_alt_routes), null, Modifier.padding(end = 8.dp).size(18.dp))
            Text(stringResource(R.string.faster_way, formatDuration(saves)), style = MaterialTheme.typography.titleSmall)
        }
        FilledTonalIconButton(onDismiss, shapes = IconButtonDefaults.shapes()) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
        }
    }
}
