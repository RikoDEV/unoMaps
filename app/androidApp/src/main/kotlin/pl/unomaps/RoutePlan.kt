package pl.unomaps

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/** The list with the one at `from` taken out and put back at `to`. */
fun <T> moved(list: List<T>, from: Int, to: Int): List<T> =
    if (from !in list.indices || to !in list.indices) list
    else list.toMutableList().apply { add(to, removeAt(from)) }

private val Row = 56.dp
private val Mark = 28.dp

/**
 * Where the route goes: from where the user is, through each stop in turn, lettered where
 * there are several. A name is tapped to change it, and pulled by its handle to another place in the order.
 * Every screen that lists a route's points uses this; without the callbacks it only lists them.
 */
@Composable
fun WaypointCard(
    places: List<Place>,
    onEdit: ((Int) -> Unit)? = null,
    onRemove: ((Int) -> Unit)? = null,
    onMove: (from: Int, to: Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    /** How tall the list may grow before it scrolls. */
    maxRows: Dp = Dp.Unspecified,
    onBack: (() -> Unit)? = null,
    /** Given where the card is to offer another stop itself. */
    onAdd: (() -> Unit)? = null,
    /** What is left of the whole trip, shown under the list beside `onDone`. */
    total: String? = null,
    onDone: (() -> Unit)? = null,
) {
    val height = with(LocalDensity.current) { Row.toPx() }
    var dragged by remember(places) { mutableStateOf<Int?>(null) }
    var pulled by remember(places) { mutableFloatStateOf(0f) }
    Surface(
        modifier.fillMaxWidth().then(if (onEdit == null) Modifier else Modifier.glass(MaterialTheme.shapes.extraLarge, 6.dp, THICK)),
        shape = MaterialTheme.shapes.extraLarge,
        color = if (onEdit == null) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column {
            Row(Modifier.padding(start = if (onBack == null) 16.dp else 0.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
                if (onBack != null) {
                    IconButton(onBack, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                }
                // A list that is only read lies in a page that scrolls by itself.
                val scrolls = if (onEdit == null) Modifier else Modifier.verticalScroll(rememberScrollState())
                Column(Modifier.weight(1f).heightIn(max = maxRows).then(scrolls)) {
                    WaypointRow(
                        below = true,
                        mark = { HereMark(Mark - 4.dp) },
                    ) {
                        Text(
                            stringResource(R.string.your_location), style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    places.forEachIndexed { i, place ->
                        val name = place.name
                        WaypointRow(
                            above = true,
                            below = i < places.lastIndex || onAdd != null,
                            mark = { EndMark(places, i, Mark) },
                            modifier = Modifier.zIndex(if (dragged == i) 1f else 0f)
                                .graphicsLayer { translationY = if (dragged == i) pulled else 0f },
                        ) {
                            val tapped = onEdit?.let { Modifier.clickable { it(i) } } ?: Modifier
                            Column(Modifier.weight(1f).then(tapped).padding(vertical = 6.dp)) {
                                Text(
                                    name, style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (place.detail.isNotEmpty()) {
                                    Text(
                                        place.detail, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            // A route with one place to go has nothing to remove or put in order.
                            if (onRemove != null && places.size > 1) {
                                Box(
                                    Modifier.size(Row).pointerInput(places, i) {
                                        detectDragGestures(
                                            onDragStart = { dragged = i; pulled = 0f },
                                            onDrag = { change, by -> change.consume(); pulled += by.y },
                                            onDragEnd = {
                                                val to = (i + (pulled / height).roundToInt()).coerceIn(0, places.lastIndex)
                                                dragged = null
                                                onMove(i, to)
                                            },
                                            onDragCancel = { dragged = null },
                                        )
                                    },
                                    Alignment.Center,
                                ) { Icon(painterResource(R.drawable.ic_drag), stringResource(R.string.reorder_stop, name)) }
                                IconButton({ onRemove(i) }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_stop, name))
                                }
                            }
                        }
                    }
                    if (onAdd != null) {
                        WaypointRow(
                            above = true,
                            mark = {
                                Icon(
                                    painterResource(R.drawable.ic_pin), null, Modifier.size(Mark),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            modifier = Modifier.clickable(onClick = onAdd),
                        ) {
                            Text(
                                stringResource(R.string.add_stop), style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (onDone != null) {
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(total.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onDone, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.done)) }
                }
            }
        }
    }
}

/** A row of the list, with its mark joined by dots to those above and below. */
@Composable
private fun WaypointRow(
    mark: @Composable () -> Unit, modifier: Modifier = Modifier, above: Boolean = false, below: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val dots = MaterialTheme.colorScheme.outline
    Row(
        modifier.fillMaxWidth().height(Row).drawBehind {
            fun dot(y: Float) = drawCircle(dots, 1.5.dp.toPx(), Offset((Mark / 2).toPx(), y.dp.toPx()))
            if (above) listOf(3f, 9f).forEach(::dot)
            if (below) listOf(47f, 53f).forEach(::dot)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.padding(end = 14.dp).size(Mark), Alignment.Center) { mark() }
        content()
    }
}

/** The chosen route in figures: the time large with the length beside it, then why this one and when it gets there. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RouteSummary(time: String, length: String, quickest: Boolean, why: String, arrival: String) {
    Column(Modifier.padding(horizontal = 4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            Text(
                time, style = MaterialTheme.typography.headlineMediumEmphasized,
                color = if (quickest) fastColour() else MaterialTheme.colorScheme.onSurface,
            )
            Text("($length)", style = MaterialTheme.typography.headlineSmall)
        }
        Text(why, style = MaterialTheme.typography.bodyLarge)
        Text(arrival, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
