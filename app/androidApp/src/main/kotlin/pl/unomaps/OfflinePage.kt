package pl.unomaps

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box as Stack
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

/** How old an area may grow before it is said to be old. */
/** An area older than this is said to be old, and is no longer routed over before the server is asked. */
const val OLD_DAYS = 30

/** A map tile takes about this much, and the fonts, which areas share, this: measured over Warsaw and around. */
private const val BYTES_PER_TILE = 32_000L
private const val BYTES_OF_FONTS = 62_000_000L

/** The areas kept for driving without a connection. */
@Composable
fun OfflinePage(areas: OfflineAreas, onPick: () -> Unit) {
    if (areas.regions.isNotEmpty()) {
        Group {
            areas.regions.forEach { region -> row { RegionRow(it, areas, region) } }
        }
    }
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 8.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = onPick, shapes = ButtonDefaults.shapes(), modifier = Modifier.sought(stringResource(R.string.offline_add), CircleShape).fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(painterResource(R.drawable.ic_s_download), null, Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.offline_add))
        }
        if (areas.regions.isNotEmpty() && areas.progress.isEmpty()) {
            FilledTonalButton(onClick = areas::update, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.offline_update))
            }
        }
        Text(
            stringResource(R.string.offline_note),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RegionRow(shapes: ListItemShapes, areas: OfflineAreas, region: Region) {
    val context = LocalContext.current
    val progress = areas.progress[region.id]
    val failed = region.id in areas.failed
    val status = when {
        progress != null -> stringResource(R.string.offline_getting, (progress * 100).toInt())
        failed -> stringResource(R.string.offline_failed)
        region.saved == 0L -> stringResource(R.string.offline_waiting)
        System.currentTimeMillis() - region.saved > OLD_DAYS * DateUtils.DAY_IN_MILLIS || areas.pin == null ->
            stringResource(R.string.offline_old, OLD_DAYS)
        else -> stringResource(
            R.string.offline_ready, Formatter.formatShortFileSize(context, region.bytes),
            DateUtils.getRelativeTimeSpanString(region.saved, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS),
        )
    }
    SegmentedListItem(
        // Tapping does something only where there is something to do again.
        onClick = { if (failed) areas.retry(region) },
        shapes = shapes, colors = rowColours(), verticalAlignment = Alignment.CenterVertically,
        leadingContent = { RowIcon(R.drawable.ic_s_map) },
        supportingContent = {
            Column {
                Text(status)
                if (progress != null) LinearWavyProgressIndicator({ progress }, Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        },
        trailingContent = {
            IconButton(onClick = { areas.delete(region) }, shapes = IconButtonDefaults.shapes()) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.offline_delete, region.name))
            }
        },
    ) { Text(region.name) }
}

/** The map with a frame on it: what is inside the frame is what gets downloaded. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AreaPicker(areas: OfflineAreas, dark: Boolean, at: Point?, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val style = rememberStyle(dark, MapLook.Standard, buildings = false)
    val map = rememberMapState(
        baseStyle = BaseStyle.Json(style),
        initialCameraPosition = CameraPosition(
            center = at?.let { Position(it.lon, it.lat) } ?: Position(21.01, 52.23), zoom = 8.5,
        ),
    ) {}
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val left = 24.dp
        val top = 128.dp
        val right = maxWidth - left
        val bottom = (maxHeight - 232.dp).coerceAtLeast(top + 80.dp)
        MaplibreMap(
            modifier = Modifier.fillMaxSize(), state = map,
            // The map's credits stay above the card.
            viewportInsets = PaddingValues(bottom = 160.dp),
            overlay = { Credits() },
        )
        // Read off the map's own view, so it follows every drag and pinch.
        val box = map.viewport?.let { view ->
            val corners = listOf(DpOffset(left, top), DpOffset(right, top), DpOffset(left, bottom), DpOffset(right, bottom))
                .mapNotNull { view.positionFromScreenLocation(it) }
            map.cameraPosition
            if (corners.size < 4) return@let null
            Box(
                corners.minOf { it.latitude }, corners.minOf { it.longitude },
                corners.maxOf { it.latitude }, corners.maxOf { it.longitude },
            )
        }
        val tiles = box?.let(::tileCount)
        val fonts = if (areas.regions.isEmpty()) BYTES_OF_FONTS else 0L
        // Asked once the map has come to rest, of boxes rounded to about a kilometre.
        val asked = box?.takeIf { (tiles ?: 0) <= OFFLINE_TILES }?.let { Box(round(it.south), round(it.west), round(it.north), round(it.east)) }
        val extra by produceState(0L, asked) {
            value = 0
            if (asked != null) {
                delay(600)
                value = areas.extraBytes(asked)
            }
        }
        val fits = tiles != null && tiles <= OFFLINE_TILES
        val colour = if (fits) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        Canvas(Modifier.fillMaxSize()) {
            val origin = androidx.compose.ui.geometry.Offset(left.toPx(), top.toPx())
            val size = Size((right - left).toPx(), (bottom - top).toPx())
            val corner = CornerRadius(28.dp.toPx())
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, this@Canvas.size))
                addRoundRect(RoundRect(androidx.compose.ui.geometry.Rect(origin, size), corner))
            }
            drawPath(outside, Color.Black.copy(alpha = 0.35f))
            drawRoundRect(colour, origin, size, corner, style = Stroke(3.dp.toPx()))
        }
        FilledTonalIconButton(
            onClick = onClose, shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.statusBarsPadding().padding(12.dp).size(56.dp),
        ) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        Surface(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp).widthIn(max = 640.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.onMap, shadowElevation = 6.dp, border = mapRim(),
        ) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.offline_add), style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            tiles == null -> ""
                            !fits -> stringResource(R.string.offline_too_big)
                            else -> stringResource(R.string.offline_size, Formatter.formatShortFileSize(context, tiles * BYTES_PER_TILE + fonts + extra))
                        },
                        color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
                val number = stringResource(R.string.offline_area, areas.regions.size + 1)
                Stack(Modifier.padding(start = 12.dp)) {
                    Button(
                        onClick = {
                            val chosen = box ?: return@Button
                            scope.launch {
                                areas.download(nameOf(chosen) ?: number, chosen)
                                onClose()
                            }
                        },
                        enabled = fits,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.offline_download)) }
                }
            }
        }
    }
}

private fun round(degrees: Double) = Math.round(degrees * 100) / 100.0

/** The town in the middle of the box, to name it by; null if nothing can say. */
private suspend fun nameOf(box: Box): String? = try {
    PlaceApi.town(Point((box.south + box.north) / 2, (box.west + box.east) / 2))
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failed: Exception) {
    null
}
