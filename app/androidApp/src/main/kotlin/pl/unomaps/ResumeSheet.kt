package pl.unomaps

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Date
import uniffi.ferrostar.Route

/** Seen from the drive's own side: the route still being looked for, found, or not to be had. */
private class Look(val route: Route?)

/**
 * A drive that was broken off, offered again: where to, by which way, how long from here, and the choice to set off at
 * once, to look at the other ways, or to drop it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ResumeSheet(
    navigator: Navigator,
    place: Place,
    near: Point,
    dark: Boolean,
    onResume: (List<Place>, Route) -> Unit,
    onOptions: (List<Place>) -> Unit,
    onDiscard: () -> Unit,
) {
    val context = LocalContext.current
    val via = remember(place) { navigator.interruptedStops() }
    // Under a minute it is null: "0 minutes ago" reads as a fault.
    val ago = remember(place) {
        val at = navigator.interruptedAt()
        val now = System.currentTimeMillis()
        if (now - at < DateUtils.MINUTE_IN_MILLIS) null
        else DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS)
    }
    val look by produceState<Look?>(null, place, near) { value = Look(navigator.glance(place, via)) }
    val route = look?.route
    // What is reported on it, and what its jams add: the same as the route preview would say.
    val seen by produceState<Obstacles?>(null, route) {
        value = route?.let { runCatching { navigator.routeWatch.of(it) }.getOrNull() }
    }
    val style = rememberStyle(dark, navigator.look, buildings = false)

    ModalBottomSheet(
        onDismissRequest = onDiscard,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.resume_title), style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(
                    if (ago == null) stringResource(R.string.resume_just_now) else stringResource(R.string.resume_when, ago),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val path = remember(route) { route?.geometry?.map { Point(it.lat, it.lng) }.orEmpty() }
            if (path.size >= 2) {
                RouteCard(path, style, height = 200.dp, stops = via, dark = dark, to = place, slow = seen?.parts.orEmpty())
            } else {
                // The room the map will take, so that the buttons stay where they are when it arrives.
                Card(
                    Modifier.fillMaxWidth().padding(top = 8.dp).height(200.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (look == null) LoadingIndicator(Modifier.size(56.dp))
                            Text(stringResource(if (look == null) R.string.resume_looking else R.string.resume_no_look))
                        }
                    }
                }
            }

            if (route != null) {
                val seconds = route.steps.sumOf { it.duration } + (seen?.delay() ?: 0.0)
                val arrival = DateFormat.getTimeFormat(context).format(Date(System.currentTimeMillis() + (seconds * 1000).toLong()))
                val road = mainRoad(route.steps.map { it.roadName to it.distance })
                Column(Modifier.padding(horizontal = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            formatDuration(seconds),
                            style = MaterialTheme.typography.headlineMediumEmphasized,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(formatDistance(route.distance), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        listOfNotNull(
                            stringResource(R.string.resume_arrival, arrival),
                            road?.let { stringResource(R.string.via, it) },
                        ).joinToString("  •  "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    seen?.let { ObstacleChips(it) }
                }
            }

            // From where the phone is, through the stops still ahead, to where it all ends.
            WaypointCard(via + place)

            val size = ButtonDefaults.MediumContainerHeight
            Button(
                onClick = { route?.let { onResume(via, it) } },
                enabled = route != null,
                modifier = Modifier.fillMaxWidth().height(size),
                shapes = ButtonDefaults.shapesFor(size),
            ) {
                Icon(painterResource(R.drawable.ic_navigation), null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.resume), style = ButtonDefaults.textStyleFor(size))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDiscard, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.resume_discard))
                }
                FilledTonalButton(onClick = { onOptions(via) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.resume_options))
                }
            }
        }
    }
}
