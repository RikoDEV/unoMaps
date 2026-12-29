package pl.unomaps

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.map.MapState
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.categoryOf

/** Something drawn on a road, as told to whoever taps it. */
sealed interface RoadFact {
    /** Reports and cameras of one kind; `metres` where it is a stretch. */
    data class Told(
        val kind: String, val count: Int, val confirmed: Boolean, val limit: Int?, val metres: Double?,
    ) : RoadFact

    /** A stretch over which the average speed is measured. */
    data class Control(val limit: Int?, val metres: Double) : RoadFact

    /** How the others are driving here: 0 free, 1 slow, 2 heavy, 3 standing. */
    data class Flow(val level: Int, val kmh: Int) : RoadFact
}

/**
 * What is drawn within `reach` metres of `at`, the reported first. `only` stands in for the area's own points where the
 * map shows others, and `warned` is what a card already tells of.
 */
fun factsAt(
    at: Point, reach: Double, area: Area, traffic: List<Congestion>, only: List<Heard>? = null,
    warned: Spot? = null,
): List<RoadFact> {
    val spots = area.spots.associateBy { it.id }
    val shown = only ?: area.spots.map { Heard(it.id, it.kind, it.point, it.bearing, it.confirmed, area.ends[it.id]) }
    val told = shown.filter { it.id != warned?.id }.filter {
        // A declared flight is drawn as wide as it is.
        val wide = if (it.kind == "drone_declared") spots[it.id]?.size ?: 0.0 else 0.0
        distanceMetres(it.at, at) <= maxOf(reach, wide) || it.end?.let { end -> onLine(listOf(it.at, end), at).off <= reach } == true
    }.groupBy { it.kind }.map { (kind, same) ->
        RoadFact.Told(
            kind, same.size, same.any { it.confirmed }, same.firstNotNullOfOrNull { spots[it.id]?.limit?.toInt() },
            same.firstNotNullOfOrNull { one -> one.end?.let { distanceMetres(one.at, it) } },
        )
    }
    val control = area.sections.map { it to onLine(it.shape.map { p -> Point(p.lat, p.lon) }, at).off }
        .filter { it.second <= reach }.minByOrNull { it.second }
        ?.let { (section, _) -> RoadFact.Control(section.limit?.toInt(), section.length) }
    // Each direction is drawn to the right of its line; of two along one road, the side tapped is the one meant.
    val flow = traffic.map { it to onLine(it.line, at) }.filter { it.second.off <= reach }
        .minByOrNull { (_, on) -> on.off + if (on.right) 0.0 else reach / 4 }
        ?.let { (stretch, _) -> RoadFact.Flow(stretch.level, stretch.speed) }
    return told + listOfNotNull(control, flow)
}

/** How far a finger may miss what it points at. */
private val Finger = 22.dp

/** The place tapped and what `Finger` is there in metres, which on a leaning map differs from place to place. */
fun MapState.tapped(event: ClickEvent): Pair<Point, Double>? {
    val at = event.position?.toPoint() ?: return null
    fun beside(x: Float, y: Float) = viewport
        ?.positionFromScreenLocation(DpOffset(event.screenOffset.x + Finger * x, event.screenOffset.y + Finger * y))
        ?.let { distanceMetres(at, it.toPoint()) } ?: 0.0
    return at to maxOf(beside(1f, 0f), beside(0f, 1f), 10.0)
}

/** A new warning closes what was tapped before it: it may tell of the same thing, and matters more. */
@Composable
fun WarningCloses(watcher: Watcher, close: () -> Unit) {
    val warned = watcher.warning?.spot?.id
    LaunchedEffect(warned) { if (warned != null) close() }
}

/** What was tapped, in words. It goes away by itself, or at a tap. */
@Composable
fun RoadFacts(facts: List<RoadFact>, onClose: () -> Unit, modifier: Modifier = Modifier, above: Dp = 0.dp) {
    Column(modifier) {
        Appearing(facts.ifEmpty { null }) { shown ->
            LaunchedEffect(shown) {
                delay(8_000)
                onClose()
            }
            Surface(
                onClick = onClose,
                modifier = Modifier.padding(top = above).glass(MaterialTheme.shapes.extraLarge, 6.dp, THICK).semantics { liveRegion = LiveRegionMode.Polite },
                shape = MaterialTheme.shapes.extraLarge,
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(Modifier.padding(12.dp).padding(end = 8.dp), Arrangement.spacedBy(10.dp)) {
                    shown.take(4).forEach { FactRow(it) }
                }
            }
        }
    }
}

@Composable
private fun FactRow(fact: RoadFact) {
    val icon: Int
    val title: String
    val notes: List<String>
    when (fact) {
        is RoadFact.Told -> {
            icon = categoryIcon(categoryOf(fact.kind))
            title = stringResource(kindLabel(fact.kind)) + if (fact.count > 1) " × ${fact.count}" else ""
            notes = listOfNotNull(
                fact.limit?.let { stringResource(R.string.road_limit, it) },
                fact.metres?.let { stringResource(R.string.road_for, formatDistance(it)) },
                if (fact.confirmed) null else stringResource(R.string.unconfirmed),
            )
        }
        is RoadFact.Control -> {
            icon = R.drawable.ic_camera
            title = stringResource(R.string.section_title)
            notes = listOfNotNull(
                stringResource(R.string.road_average, formatDistance(fact.metres)),
                fact.limit?.let { stringResource(R.string.road_limit, it) },
            )
        }
        is RoadFact.Flow -> {
            icon = R.drawable.ic_jam
            title = stringResource(
                when (fact.level) {
                    0 -> R.string.traffic_free
                    1 -> R.string.traffic_slow
                    2 -> R.string.kind_jam
                    else -> R.string.kind_standstill
                },
            )
            notes = listOfNotNull(fact.kmh.takeIf { it > 0 }?.let { stringResource(R.string.road_about, it) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(painterResource(icon), null, Modifier.size(40.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (notes.isNotEmpty()) Text(notes.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
