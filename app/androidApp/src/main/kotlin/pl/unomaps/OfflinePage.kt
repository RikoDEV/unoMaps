package pl.unomaps

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.math.log2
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

/** An area older than this is said to be old, and is no longer routed over before the server is asked. */
const val OLD_DAYS = 30

/** The fonts, which areas share, take about this much: measured over Warsaw and around. */
private const val BYTES_OF_FONTS = 62_000_000L

/** Asks to be allowed to say how a download goes with the app left; refused, it goes on unseen. */
@Composable
private fun askToNotify(): () -> Unit {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return { if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
}

/** The areas kept for driving without a connection. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OfflinePage(areas: OfflineAreas, navigator: Navigator, model: MapViewModel, onPicker: (String) -> Unit) {
    val context = LocalContext.current
    val notify = askToNotify()
    val size = { bytes: Long -> Formatter.formatShortFileSize(context, bytes) }
    var renaming by remember { mutableStateOf<Region?>(null) }
    var deleting by remember { mutableStateOf<Region?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var alongRoute by remember { mutableStateOf<List<Box>?>(null) }

    if (areas.regions.isNotEmpty()) {
        val used by produceState(0L, areas.regions) { value = areas.used() }
        Group {
            row {
                InfoRow(
                    it, stringResource(R.string.offline_used, size(used)),
                    stringResource(R.string.offline_free, size(areas.free())), R.drawable.ic_s_folder,
                )
            }
            if (areas.updateWaiting) row {
                ActionRow(
                    it, stringResource(R.string.offline_update_waiting), { areas.update(mobile = true) },
                    stringResource(R.string.offline_use_mobile), leading = { RowIcon(R.drawable.ic_s_clock) },
                )
            }
        }
        LaunchedEffect(Unit) { areas.look() }
        // Offered only where there is something to take: newer data, or an area grown old.
        val due = areas.newer || areas.regions.any { it.saved > 0 && old(areas, it) }
        Group(R.string.offline_areas) {
            areas.regions.forEach { region ->
                row { RegionRow(it, areas, region, onPicker, { renaming = region }, { deleting = region }) }
            }
        if (due && areas.progress.isEmpty()) row {
            ActionRow(
                it, stringResource(R.string.offline_update), { areas.update() },
                stringResource(R.string.offline_newer).takeIf { areas.newer },
                leading = { RowIcon(R.drawable.ic_s_repeat) },
            )
        }
        }
    }

    // What is not yet held of where the driver lives, works and keeps going.
    val log = navigator.trips
    LaunchedEffect(Unit) { log.load() }
    val places = model.saved.filter { it.list == SavedList.Home || it.list == SavedList.Work }
    val wanted = places.map { it.list.label to it.point } +
        frequentEnds(log.trips.mapNotNull { it.path.lastOrNull() })
            .filter { end -> places.none { distanceMetres(it.point, end) < 5_000 } }.take(2)
            .map { R.string.offline_often to it }
    val missing = wanted.filter { (_, point) -> areas.regions.none { point in it.box } }
    if (missing.isNotEmpty()) {
        val scope = rememberCoroutineScope()
        Group(R.string.offline_suggested) {
            missing.forEach { (label, point) ->
                row {
                    val name = stringResource(label)
                    ActionRow(
                        it, stringResource(R.string.offline_around, name),
                        {
                            val box = boxAround(point)
                            notify()
                            scope.launch { areas.download(nameOf(box) ?: name, box) }
                        },
                        leading = { RowIcon(R.drawable.ic_s_download) },
                    )
                }
            }
        }
    }

    val line = navigator.routeLine()
    Group(R.string.offline_get) {
        row {
            ActionRow(
                it, stringResource(R.string.offline_add), { onPicker("new") },
                stringResource(R.string.offline_add_note), leading = { RowIcon(R.drawable.ic_s_map) },
            )
        }
        row {
            ActionRow(
                it, stringResource(R.string.offline_region), { choosing = true },
                stringResource(R.string.offline_region_note), leading = { RowIcon(R.drawable.ic_s_download) },
            )
        }
        if (line.size > 1) row {
            ActionRow(
                it, stringResource(R.string.offline_route), { alongRoute = corridor(line) },
                stringResource(R.string.offline_route_note), leading = { RowIcon(R.drawable.ic_s_road) },
            )
        }
    }
    Group(R.string.offline_downloads) {
        row {
            SwitchRow(it, R.string.offline_wifi, areas.wifiOnly, R.drawable.ic_s_globe, R.string.offline_wifi_note, areas::wifiOnly)
        }
        row {
            SwitchRow(it, R.string.offline_auto, areas.autoUpdate, R.drawable.ic_s_auto, R.string.offline_auto_note, areas::autoUpdate)
        }
    }
    Text(
        stringResource(R.string.offline_note),
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    renaming?.let { region ->
        var name by rememberSaveable(region.id) { mutableStateOf(region.name) }
        Ask(
            stringResource(R.string.offline_rename), R.string.servers_save, { renaming = null },
            {
                if (name.isNotBlank()) areas.rename(region, name.trim())
                renaming = null
            },
        ) { OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true) }
    }
    deleting?.let { region ->
        Ask(
            stringResource(R.string.offline_delete_title, region.name), R.string.offline_remove, { deleting = null },
            {
                areas.delete(region)
                deleting = null
            },
        ) {
            Text(
                if (region.saved == 0L) stringResource(R.string.offline_delete_unfinished)
                else stringResource(R.string.offline_delete_note, size(region.bytes)),
            )
        }
    }
    if (choosing) {
        Ask(stringResource(R.string.offline_region), null, { choosing = false }, {}) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                VOIVODESHIPS.forEach { (name, box) ->
                    val bytes = tileCount(box) * BYTES_PER_TILE
                    TextButton(
                        onClick = {
                            notify()
                            areas.download(name, box)
                            choosing = false
                        },
                        enabled = bytes < areas.free(),
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(name, Modifier.weight(1f))
                        Text(stringResource(R.string.offline_size, size(bytes)))
                    }
                }
            }
        }
    }
    alongRoute?.let { pieces ->
        val bytes = pieces.sumOf { tileCount(it) } * BYTES_PER_TILE
        val to = navigator.destination?.name.orEmpty()
        val base = if (to.isEmpty()) stringResource(R.string.offline_route_name) else stringResource(R.string.offline_route_to, to)
        Ask(
            stringResource(R.string.offline_route), R.string.offline_download, { alongRoute = null },
            {
                notify()
                pieces.forEachIndexed { i, box ->
                    areas.download(if (pieces.size == 1) base else "$base (${i + 1}/${pieces.size})", box)
                }
                alongRoute = null
            },
        ) { Text(stringResource(R.string.offline_route_size, pieces.size, size(bytes))) }
    }
}

private fun old(areas: OfflineAreas, region: Region) =
    System.currentTimeMillis() - region.saved > OLD_DAYS * DateUtils.DAY_IN_MILLIS || areas.pin == null

/** A dialog with a way out, and a way on where `confirm` names one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Ask(title: String, confirm: Int?, onClose: () -> Unit, onConfirm: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = onClose,
        title = { Text(title) },
        text = content,
        confirmButton = {
            if (confirm != null) Button(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text(stringResource(confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onClose, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.servers_cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RegionRow(
    shapes: ListItemShapes, areas: OfflineAreas, region: Region,
    onPicker: (String) -> Unit, onRename: () -> Unit, onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val progress = areas.progress[region.id]
    val failed = areas.failed[region.id]
    val waiting = region.id in areas.waiting
    val old = old(areas, region)
    val status = when {
        progress != null -> stringResource(R.string.offline_getting, (progress * 100).toInt())
        region.paused -> stringResource(R.string.offline_paused)
        waiting -> stringResource(R.string.offline_wifi_waiting)
        failed != null -> stringResource(failed.label)
        region.saved == 0L -> stringResource(R.string.offline_waiting)
        old -> stringResource(R.string.offline_old, OLD_DAYS)
        else -> stringResource(
            R.string.offline_ready, Formatter.formatShortFileSize(context, region.bytes),
            DateUtils.getRelativeTimeSpanString(region.saved, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS),
        )
    }
    // What of driving without a connection the area gives, as the node handed it out.
    val holds = if (region.saved == 0L) "" else listOfNotNull(
        stringResource(R.string.offline_has_map),
        stringResource(R.string.offline_has_routes).takeIf { region.tiles.isNotEmpty() },
        stringResource(R.string.offline_has_places).takeIf { region.places.isNotEmpty() },
    ).joinToString(", ")
    var menu by remember { mutableStateOf(false) }
    SegmentedListItem(
        // Tapping does something only where there is something to go on with.
        onClick = {
            if (waiting) areas.retry(region, mobile = true)
            else if (region.paused || failed != null) areas.retry(region)
        },
        shapes = shapes, colors = rowColours(), verticalAlignment = Alignment.CenterVertically,
        leadingContent = { RowIcon(R.drawable.ic_s_map) },
        supportingContent = {
            Column {
                Text(status)
                if (holds.isNotEmpty()) Text(holds)
                if (progress != null) LinearWavyProgressIndicator({ progress }, Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        },
        trailingContent = {
            Stack {
                IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.servers_more))
                }
                FloatingMenu(menu, { menu = false }) {
                    @Composable
                    fun item(label: Int, icon: Int, act: () -> Unit) = DropdownMenuItem(
                        { Text(stringResource(label)) },
                        {
                            menu = false
                            act()
                        },
                        leadingIcon = { Icon(painterResource(icon), null) },
                    )
                    item(R.string.offline_show, R.drawable.ic_s_map) { onPicker("show:${region.id}") }
                    when {
                        progress != null || waiting -> item(R.string.offline_pause, R.drawable.ic_close) { areas.pause(region) }
                        region.paused || failed != null -> item(R.string.offline_resume, R.drawable.ic_s_download) { areas.retry(region) }
                        old -> item(R.string.offline_refresh, R.drawable.ic_s_repeat) { areas.retry(region) }
                    }
                    item(R.string.offline_rename, R.drawable.ic_tune, onRename)
                    item(R.string.offline_change, R.drawable.ic_s_ruler) { onPicker("change:${region.id}") }
                    item(R.string.offline_remove, R.drawable.ic_s_remove, onDelete)
                }
            }
        },
    ) { Text(region.name) }
}

/** The map with a frame on it: what is inside the frame is what gets downloaded. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AreaPicker(areas: OfflineAreas, dark: Boolean, at: Point?, mode: String, onClose: () -> Unit) {
    // "new", or "change:" or "show:" and the area it is about.
    val about = remember(mode) { areas.regions.firstOrNull { it.id == mode.substringAfter(':', "") } }
    val showing = mode.startsWith("show:")
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val style = rememberStyle(dark, MapLook.Standard, buildings = false)
    val map = rememberMapState(
        baseStyle = BaseStyle.Json(style),
        initialCameraPosition = about?.box?.let { box ->
            CameraPosition(
                center = Position((box.west + box.east) / 2, (box.south + box.north) / 2),
                // As wide as the frame, on a phone held upright.
                zoom = log2(200 / (box.east - box.west)).coerceIn(4.0, 12.0),
            )
        } ?: CameraPosition(center = at?.let { Position(it.lon, it.lat) } ?: Position(21.01, 52.23), zoom = 8.5),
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
        val asked = box?.takeIf { !showing }?.takeIf { (tiles ?: 0) <= OFFLINE_TILES }?.let { Box(round(it.south), round(it.west), round(it.north), round(it.east)) }
        val offer by produceState<OfflineAreas.Offer?>(null, asked) {
            value = null
            if (asked != null) {
                delay(600)
                value = areas.offer(asked)
            }
        }
        val estimate = (tiles ?: 0) * BYTES_PER_TILE + fonts + (offer?.bytes ?: 0)
        val roomy = estimate < areas.free()
        val fits = tiles != null && tiles <= OFFLINE_TILES && roomy
        val colour = if (fits) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        val held = MaterialTheme.colorScheme.tertiary
        // Where each saved area lies on the screen now.
        val outlines = map.viewport?.let { view ->
            map.cameraPosition
            areas.regions.map { region ->
                region.id to listOf(
                    view.screenLocationFromPosition(Position(region.box.west, region.box.north)),
                    view.screenLocationFromPosition(Position(region.box.east, region.box.south)),
                )
            }
        }.orEmpty()
        Canvas(Modifier.fillMaxSize()) {
            outlines.forEach { (id, corners) ->
                val (from, to) = corners.map { at -> at?.let { androidx.compose.ui.geometry.Offset(it.x.toPx(), it.y.toPx()) } }
                if (from == null || to == null) return@forEach
                val whole = Size(to.x - from.x, to.y - from.y)
                drawRect(held.copy(alpha = if (id == about?.id) 0.25f else 0.12f), from, whole)
                drawRect(held, from, whole, style = Stroke(2.dp.toPx()))
            }
            if (showing) return@Canvas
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
                    Text(
                        if (showing) about?.name.orEmpty() else stringResource(R.string.offline_add),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!showing) Text(
                        when {
                            tiles == null -> ""
                            !roomy -> stringResource(R.string.offline_why_space)
                            !fits -> stringResource(R.string.offline_too_big)
                            else -> stringResource(R.string.offline_size, Formatter.formatShortFileSize(context, estimate))
                        },
                        color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    ) else Text(
                        stringResource(R.string.offline_coverage_note),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    offer?.takeIf { !it.routes || !it.places }?.let {
                        Text(
                            stringResource(
                                if (!it.routes && !it.places) R.string.offline_no_extras
                                else if (!it.routes) R.string.offline_no_routes else R.string.offline_no_places,
                            ),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                val number = stringResource(R.string.offline_area, areas.regions.size + 1)
                val notify = askToNotify()
                if (!showing) Stack(Modifier.padding(start = 12.dp)) {
                    Button(
                        onClick = {
                            val chosen = box ?: return@Button
                            notify()
                            scope.launch {
                                areas.download(about?.name ?: nameOf(chosen) ?: number, chosen, replaces = about?.id)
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
