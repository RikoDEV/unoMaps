package pl.unomaps

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.roundToInt
import org.maplibre.compose.map.MapState
import org.maplibre.spatialk.geojson.Position
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.categoryOf

/** How far along the way from `from` to `to` it enters `box`, from 0 to 1, or null if it does not. */
private fun entering(from: Offset, to: Offset, box: Rect): Float? {
    var enters = 0f
    var leaves = 1f
    for ((start, way, low, high) in listOf(
        listOf(from.x, to.x - from.x, box.left, box.right), listOf(from.y, to.y - from.y, box.top, box.bottom),
    )) {
        if (way == 0f) {
            if (start < low || start > high) return null
            continue
        }
        val a = (low - start) / way
        val b = (high - start) / way
        enters = maxOf(enters, minOf(a, b))
        leaves = minOf(leaves, maxOf(a, b))
    }
    return enters.takeIf { it <= leaves }
}

/**
 * Where to hold the mark of something at `spot` that cannot be seen on the map: on the way to it from the `car`, at the
 * edge of the `free` part of the screen or of the `cards` lying on it. Null where it is in plain sight.
 */
fun heldAt(spot: Offset, car: Offset, free: Rect, cards: Rect): Offset? {
    if (free.contains(spot) && !cards.contains(spot)) return null
    if (!free.contains(car) || cards.contains(car)) return null
    val way = spot - car
    // From the far end back, the way comes into the free part where it left it.
    val out = 1f - (entering(spot, car, free) ?: return null)
    return car + way * minOf(out, entering(car, spot, cards) ?: 1f)
}

/** Whether enough is seen of a mark at `spot`: not past an edge of the `open` map, nor covered, by more than `most`. */
fun inSight(spot: Offset, open: Rect, covers: List<Rect>, most: Float): Boolean =
    open.deflate(most).contains(spot) && covers.none { it.deflate(most).run { !isEmpty && contains(spot) } }

/**
 * The next thing on the road, while the map following the car does not reach it or the cards cover it: its mark waits
 * at the edge, pointing the way. The speed pill tells of things kilometres off, and the map shows a few hundred metres.
 * `cards` are where `DriveCards` lie, and the free part of the map begins at `top`, which is theirs if not given.
 * Where the map is seen above that too, it is from `seenFrom` on, and `covers` are all the things lying on it.
 */
@Composable
fun ComingMark(
    map: MapState, watcher: Watcher, pose: () -> Pose?, cards: Rect, right: Dp = 0.dp, top: Float = cards.top,
    seenFrom: Float = top, covers: List<Rect> = listOf(cards), onLook: (Spot) -> Unit,
) {
    val spot = (watcher.warning ?: watcher.coming)?.spot ?: return
    val density = LocalDensity.current
    val lying by rememberUpdatedState(cards)
    val begins by rememberUpdatedState(top)
    val seen by rememberUpdatedState(seenFrom)
    val covering by rememberUpdatedState(covers)
    val held by remember(map, spot, right, density) {
        derivedStateOf {
            val at = pose() ?: return@derivedStateOf null
            val viewport = map.viewport ?: return@derivedStateOf null
            // Where things are on the screen changes with the camera.
            map.cameraPosition
            fun onScreen(lat: Double, lon: Double) =
                viewport.screenLocationFromPosition(Position(longitude = lon, latitude = lat))
                    ?.let { with(density) { Offset(it.x.toPx(), it.y.toPx()) } }
            val car = onScreen(at.lat, at.lon) ?: return@derivedStateOf null
            val there = onScreen(spot.at.lat, spot.at.lon) ?: return@derivedStateOf null
            if (lying.isEmpty) return@derivedStateOf null
            with(density) {
                val room = 26.dp.toPx()
                val width = viewport.size.width.toPx() - right.toPx()
                val open = Rect(0f, seen, width, viewport.size.height.toPx())
                // Two marks of one thing side by side would look like two things.
                if (inSight(there, open, covering, 8.dp.toPx())) return@derivedStateOf null
                val free = Rect(room, begins + room, width - room, viewport.size.height.toPx())
                heldAt(there, car, free, lying.inflate(room))?.let { it to there - car }
            }
        }
    }
    if (held == null) return
    val category = categoryOf(spot.kind)
    val colour = badgeColour(category)
    Box(
        Modifier
            .offset {
                val (at, _) = held ?: return@offset IntOffset.Zero
                IntOffset((at.x - 24.dp.toPx()).roundToInt(), (at.y - 24.dp.toPx()).roundToInt())
            }
            .size(48.dp)
            .drawBehind {
                val (_, way) = held ?: return@drawBehind
                val tail = Path().apply {
                    moveTo(center.x, center.y - 24.dp.toPx())
                    lineTo(center.x + 10.dp.toPx(), center.y - 11.dp.toPx())
                    lineTo(center.x - 10.dp.toPx(), center.y - 11.dp.toPx())
                    close()
                }
                rotate(Math.toDegrees(atan2(way.x, -way.y).toDouble()).toFloat()) {
                    drawPath(tail, Color.White, style = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
                    drawPath(tail, colour)
                }
            }
            .clickable(
                remember { MutableInteractionSource() }, indication = null,
                onClickLabel = stringResource(R.string.show_on_map),
            ) { onLook(spot) },
        contentAlignment = Alignment.Center,
    ) {
        // The very mark the map has for it.
        Image(painterResource(categoryIcon(category)), stringResource(kindLabel(spot.kind)), Modifier.size(30.dp))
    }
}
