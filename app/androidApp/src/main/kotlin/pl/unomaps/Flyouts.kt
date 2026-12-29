package pl.unomaps

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.IconButton
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import uniffi.unomaps_core.SectionState
import uniffi.unomaps_core.SectionView
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.Warning
import uniffi.unomaps_core.categoryOf

// What the road ahead holds, as cards over the map in either driving screen. They share one shape, one surface and one
// layout: a picture on the left, the number that matters large beside it, and anything secondary in a strip below.

val SectionWithin = Color(0xFF1E7B34)
val SectionFast = Color(0xFFF9AB00)
val SectionOver = Color(0xFFD93025)

/** With `snug` only as wide as what it says, so that the map beside it is seen. */
@Composable
private fun Flyout(modifier: Modifier = Modifier, snug: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        if (snug) modifier.width(IntrinsicSize.Max) else modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.onMap,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 6.dp,
        border = mapRim(),
    ) { Column(content = content) }
}

/** The strip along the bottom of a card, as under the turn banner. */
@Composable
private fun Strip(
    colour: Color = MaterialTheme.colorScheme.onMapStrip,
    content: Color = MaterialTheme.colorScheme.onSurface,
    inside: @Composable () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), color = colour, contentColor = content) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { inside() }
    }
}

/** The average so far, marked if it is not of the whole section. */
private val SectionView.averageText: String
    get() = (if (partial && average != null) "~" else "") + (average?.toString() ?: "–")

/** An average-speed section in one line, under a warning that came up inside it. */
@Composable
private fun SectionLine(view: SectionView) {
    val (colour, ink) = stateColours(view.state)
    Strip(colour, ink) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(stringResource(R.string.section_left, formatDistance(view.left)), style = MaterialTheme.typography.titleSmall)
            val advise = view.advise?.takeIf { view.state == SectionState.OVER }
            Text(
                "${stringResource(R.string.section_avg)} ${view.averageText}" +
                    (advise?.let { "  ·  ${stringResource(R.string.section_advise)} $it" } ?: ""),
                style = MaterialTheme.typography.titleSmall,
            )
        }
    }
}

/** A small rounded label, for what qualifies a warning. */
@Composable
private fun Tag(text: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun WarningCard(
    warning: Warning, next: Warning?, onSkip: () -> Unit, onLook: ((Spot) -> Unit)?,
    speed: @Composable () -> Unit, section: SectionView?, limit: Int?,
) {
    // A new state for each warning, or the next one would arrive already swiped away.
    key(warning.spot.id) {
        SwipeToDismissBox(
            rememberSwipeToDismissBoxState(),
            backgroundContent = {},
            onDismiss = { onSkip() },
        ) { WarningContent(warning, next, onLook, speed, section, limit) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WarningContent(
    warning: Warning, next: Warning?, onLook: ((Spot) -> Unit)?, speed: @Composable () -> Unit, section: SectionView?, limit: Int?,
) {
    Flyout(snug = true) {
        Row(
            Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompositionLocalProvider(LocalOnCard provides true) { speed() }
            // The picture and the distance: a tap shows where on the map that is.
            val look = if (onLook == null) Modifier else Modifier.clip(MaterialTheme.shapes.large)
                .clickable(onClickLabel = stringResource(R.string.show_on_map)) { onLook(warning.spot) }
            Row(
                // Room at the end, or the rounded corners would cut into the words.
                Modifier.weight(1f, fill = false).then(look).padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Badge(categoryOf(warning.spot.kind), kindGlyph(warning.spot.kind), 52.dp)
                Column(Modifier.weight(1f, fill = false)) {
                    Text(formatDistance(warning.distance), style = MaterialTheme.typography.headlineMediumEmphasized, maxLines = 1)
                    // One line of words for what it is and what qualifies that: chips of their own made the card tall.
                    Text(
                        listOfNotNull(
                            spotName(LocalContext.current, warning.spot),
                            limit?.let { "$it km/h" },
                            stringResource(R.string.other_side).takeIf { warning.otherSide },
                            stringResource(R.string.unconfirmed).takeIf { !warning.spot.confirmed },
                            PluginNames.of(warning.spot.id),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        section?.let { SectionLine(it) }
        if (next != null) {
            Strip {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Badge(categoryOf(next.spot.kind), kindGlyph(next.spot.kind), 26.dp)
                    Text(
                        stringResource(R.string.then, spotName(LocalContext.current, next.spot), formatDistance(next.distance)),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

/**
 * "Still there?", with a bar running out as the question does. Two large buttons: the driver glances, taps, and looks
 * back at the road. Or, if chosen, a swipe anywhere on the card: right for still there, left for gone.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConfirmCard(spot: Spot, swipe: Boolean, answer: (Boolean) -> Unit) {
    var dragged by remember(spot.id) { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    val far = with(LocalDensity.current) { 80.dp.toPx() }
    val left = remember(spot.id) { Animatable(1f) }
    LaunchedEffect(spot.id) { left.animateTo(0f, tween(ASK_MS.toInt(), easing = LinearEasing)) }
    val gesture = if (!swipe) Modifier else Modifier.draggable(
        rememberDraggableState { dragged += it },
        Orientation.Horizontal,
        onDragStopped = {
            if (dragged > far) answer(true) else if (dragged < -far) answer(false)
            dragged = 0f
        },
    )
    Flyout(gesture) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Badge(categoryOf(spot.kind), kindGlyph(spot.kind), 48.dp)
                Column {
                    Text(stringResource(R.string.still_there), style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(spotNameAndSource(LocalContext.current, spot), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (swipe) {
                // A track with a knob that follows the finger, the answers at its ends.
                Surface(
                    Modifier.fillMaxWidth().height(64.dp).onSizeChanged { width = it.width },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Answer(stringResource(R.string.there_gone), dragged < -far, Modifier.align(Alignment.CenterStart))
                        Answer(stringResource(R.string.there_yes), dragged > far, Modifier.align(Alignment.CenterEnd))
                        val knob = with(LocalDensity.current) { 56.dp.toPx() }
                        val reach = ((width - knob) / 2).coerceAtLeast(0f)
                        Surface(
                            Modifier.offset { IntOffset(dragged.coerceIn(-reach, reach).roundToInt(), 0) }.size(56.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            shadowElevation = 3.dp,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_swipe), null, Modifier.size(28.dp))
                            }
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val tall = Modifier.weight(1f).heightIn(min = 64.dp)
                    val words = MaterialTheme.typography.titleLargeEmphasized
                    FilledTonalButton({ answer(false) }, shapes = ButtonDefaults.shapes(), modifier = tall) {
                        Icon(painterResource(R.drawable.ic_close), null, Modifier.size(24.dp))
                        Text(stringResource(R.string.there_gone), Modifier.padding(start = 8.dp), style = words)
                    }
                    Button({ answer(true) }, shapes = ButtonDefaults.shapes(), modifier = tall) {
                        Icon(painterResource(R.drawable.ic_check), null, Modifier.size(24.dp))
                        Text(stringResource(R.string.there_yes), Modifier.padding(start = 8.dp), style = words)
                    }
                }
            }
        }
        // Inset, or the card's round corners cut its ends off.
        LinearProgressIndicator(
            progress = { left.value },
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 10.dp).height(4.dp),
            drawStopIndicator = {},
        )
    }
}

/** One end of the swipe track; lights up when letting go there would choose it. */
@Composable
private fun Answer(text: String, chosen: Boolean, modifier: Modifier) {
    Surface(
        modifier.padding(horizontal = 4.dp).height(56.dp).widthIn(min = 96.dp),
        shape = CircleShape,
        color = if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        contentColor = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun stateColours(state: SectionState): Pair<Color, Color> = when (state) {
    SectionState.WITHIN -> SectionWithin to Color.White
    SectionState.FAST -> SectionFast to Color.Black
    SectionState.OVER, SectionState.LOST -> SectionOver to Color.White
    SectionState.UNKNOWN -> MaterialTheme.colorScheme.onMapStrip to MaterialTheme.colorScheme.onSurface
}

/**
 * Average-speed section. It takes the speed pill's place, sign and current speed together, so that the screen holds one
 * thing fewer: then what is left, the average as a coloured badge, progress, and what to do.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SectionCard(view: SectionView, speed: @Composable () -> Unit) {
    val (colour, ink) = stateColours(view.state)
    Flyout {
        Row(
            Modifier.padding(start = 8.dp, end = 10.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompositionLocalProvider(LocalOnCard provides true) { speed() }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.section_title) + if (view.estimated) " ≈" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.section_left, formatDistance(view.left)),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
            }
            Surface(shape = MaterialTheme.shapes.large, color = colour, contentColor = ink) {
                Column(
                    Modifier.widthIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        view.average?.toString() ?: "–",
                        fontSize = 24.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Black,
                    )
                    Text(stringResource(R.string.section_avg), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        LinearWavyProgressIndicator(
            progress = { (1 - view.left / view.length).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            color = if (view.state == SectionState.UNKNOWN) MaterialTheme.colorScheme.outline else colour,
        )
        val advise = view.advise?.let { "${stringResource(R.string.section_advise)} $it km/h" }
        val line = when (view.state) {
            SectionState.OVER -> listOfNotNull(stringResource(R.string.section_risk), advise).joinToString(" · ")
            SectionState.LOST -> stringResource(R.string.section_lost)
            SectionState.UNKNOWN -> stringResource(
                if (view.partial && view.average != null) R.string.section_partial else R.string.section_unknown,
            )
            else -> advise
        }
        if (line != null) {
            val alarm = view.state == SectionState.OVER || view.state == SectionState.LOST
            Strip(
                if (alarm) colour else MaterialTheme.colorScheme.onMapStrip,
                if (alarm) ink else MaterialTheme.colorScheme.onSurface,
            ) { Text(line, style = MaterialTheme.typography.titleSmall) }
        }
    }
}

/** A short word to the driver: sent, failed, rerouting. */
@Composable
fun Toast(text: String, icon: Int? = null) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icon?.let { Icon(painterResource(it), null, Modifier.size(20.dp)) }
            Text(text, style = MaterialTheme.typography.titleSmall)
        }
    }
}

/** Shows a card while there is something to put in it, growing in and shrinking away, the last content going with it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T : Any> ColumnScope.Appearing(value: T?, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    val space = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    val colour = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedVisibility(
        value != null,
        enter = expandVertically(space, clip = false) + fadeIn(colour),
        exit = shrinkVertically(space, clip = false) + fadeOut(colour),
    ) { last?.let { content(it) } }
}

/** Says that others liked what was reported or liked. Needs no touch, and goes by itself. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThanksCard(thanks: Thanks, onShown: () -> Unit) {
    LaunchedEffect(thanks) {
        delay(8_000)
        onShown()
    }
    val drivers = thanks.mine + thanks.liked
    val text = when {
        thanks.liked == 0 -> R.plurals.thanks_mine
        thanks.mine == 0 -> R.plurals.thanks_liked
        else -> R.plurals.thanks_both
    }
    Flyout {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(56.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_thumb_up), null, Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(pluralStringResource(text, drivers, drivers), style = MaterialTheme.typography.titleMediumEmphasized)
                thanks.kind?.let {
                    Text(stringResource(kindLabel(it)), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** `speed` is the speed pill: above the cards, or in the one that is up. Null where the screen has a place of its own for it. */
@Composable
fun DriveCards(
    watcher: Watcher, modifier: Modifier = Modifier, onLook: ((Spot) -> Unit)? = null,
    speed: (@Composable () -> Unit)? = null,
) {
    // On its side the screen has the road in the middle: keep the cards clear of the car.
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val width = if (wide) Modifier.widthIn(max = 340.dp) else Modifier
    Column(modifier.then(width)) {
        // The gap is inside each card's wrapper, so that an absent card leaves none.
        val gap = Modifier.padding(bottom = 6.dp)
        // A card about the road holds the speed itself, so that there is one thing to read and not two.
        if (speed != null && watcher.section == null && watcher.warning == null) Box(gap) { speed() }
        // With a warning up, the section is a line on the warning's card. Neither holds the speed as it leaves.
        Appearing(watcher.section.takeIf { watcher.warning == null }) {
            Box(gap) { SectionCard(it) { if (watcher.warning == null) speed?.invoke() } }
        }
        Appearing(watcher.warning) { Box(gap) { WarningCard(
                    it, watcher.next, { watcher.skip(it.spot) }, onLook,
                    speed = { if (watcher.warning != null) speed?.invoke() },
                    section = watcher.section,
                    limit = watcher.limitThere(it),
                ) } }
        // Never in the way of a warning: it waits.
        Appearing(watcher.thanks.takeIf { watcher.warning == null }) {
            Box(gap) { ThanksCard(it, watcher::thanked) }
        }
        Appearing(Connection.trouble.takeIf { watcher.warning == null }) { Box(gap) { ConnectionCard(it) } }
    }
}

/** How the last thing sent went. At the bottom of the screen, clear of the road and of the cards about it. */
@Composable
fun Notice(watcher: Watcher, modifier: Modifier = Modifier) {
    Column(modifier) {
        Appearing(watcher.notice) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Said(it)
            }
        }
    }
}

@Composable
fun Said(notice: Int) = Toast(stringResource(notice), if (notice == R.string.report_thanks) R.drawable.ic_check else null)

/**
 * "Still there?" about what was just passed. At the bottom of the screen: near the thumb, and clear of the road ahead,
 * which the cards at the top are about.
 */
@Composable
fun AskCard(watcher: Watcher, modifier: Modifier = Modifier) {
    Column(modifier.widthIn(max = 420.dp)) {
        // The driver's own question comes before the app's.
        Appearing(watcher.limitAt) { LimitCard(watcher::pickLimit, watcher::dropLimit) }
        if (watcher.limitAt == null) Appearing(watcher.ask) { ConfirmCard(it, watcher.swipe, watcher::answer) }
    }
}

private val Limits = listOf(20, 30, 40, 50, 60, 70, 80, 90, 100, 120, 140)

/** How long the limits are offered. Left alone, nothing is sent. */
private const val PICK_MS = 12_000

/** The limits as signs, to tap the one that stands by the road. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LimitCard(pick: (Int?) -> Unit, close: () -> Unit) {
    val left = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        left.animateTo(0f, tween(PICK_MS, easing = LinearEasing))
        close()
    }
    Flyout(Modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.limit_which), Modifier.weight(1f).padding(start = 4.dp),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                IconButton(close, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
                }
            }
            LinearWavyProgressIndicator(progress = { left.value }, Modifier.fillMaxWidth())
            // Four in a row: a target each thumb can hit without looking twice.
            (Limits + null).chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                    row.forEach { kmh ->
                        Box(Modifier.size(60.dp).clip(CircleShape).clickable { pick(kmh) }, Alignment.Center) {
                            if (kmh != null) LimitSign(Limit(kmh, estimated = false), 56.dp)
                            else Surface(
                                Modifier.size(56.dp), shape = CircleShape,
                                color = MaterialTheme.colorScheme.onMapStrip,
                            ) {
                                val unsure = stringResource(R.string.limit_unsure)
                                Box(Modifier.semantics { contentDescription = unsure }, Alignment.Center) {
                                    Text("?", style = MaterialTheme.typography.headlineMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How much of the small window the panel takes, for the map to keep the car clear of it. */
val SmallPanelHeight = 84.dp

/**
 * For the small window: one solid panel along the bottom, not pills scattered over a tiny map. The speed and its
 * limit, and under them one thing: what is coming, or else how the section is going.
 */
@Composable
fun SmallPanel(navigator: Navigator, modifier: Modifier = Modifier) {
    val watcher = navigator.watcher
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        color = speedBackground(navigator.colour),
        contentColor = speedContent(navigator.colour),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LimitOrLogo(navigator.limit, 32.dp)
                Text(navigator.speed?.toString() ?: "–", fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Black)
                Text("km/h", style = MaterialTheme.typography.labelSmall)
            }
            val warning = watcher.warning
            val section = watcher.section
            // There is room for one strip. Too fast in a section matters more than what is ahead.
            val strip = Modifier.fillMaxWidth().padding(top = 3.dp)
            if (warning != null && section?.tooFast != true) WarningStrip(warning, strip)
            else if (section != null) SectionStrip(section, strip)
        }
    }
}

private val SectionView.tooFast get() = state == SectionState.OVER && advise != null

/** What is coming, where there is no room for its card: in the small window and under the floating pill. */
@Composable
fun WarningStrip(warning: Warning, modifier: Modifier = Modifier, shadow: Dp = 0.dp, named: Boolean = false) = SmallStrip(
    MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, modifier, shadow,
) {
    Badge(categoryOf(warning.spot.kind), kindGlyph(warning.spot.kind), 26.dp)
    Text(formatDistance(warning.distance), style = MaterialTheme.typography.titleMedium, maxLines = 1)
    if (named) {
        Text(
            listOfNotNull(
                spotNameAndSource(LocalContext.current, warning.spot),
                stringResource(R.string.other_side).takeIf { warning.otherSide },
            ).joinToString(" · "),
            Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** How a section is going, in the same places. */
@Composable
fun SectionStrip(section: SectionView, modifier: Modifier = Modifier, shadow: Dp = 0.dp) {
    val (colour, ink) = stateColours(section.state)
    SmallStrip(colour, ink, modifier, shadow) {
        if (section.tooFast) SmallNumber("${section.advise}", R.string.section_advise)
        else SmallNumber(section.averageText, R.string.section_avg)
        SmallNumber(formatDistance(section.left), R.string.section_to_go)
    }
}

@Composable
private fun SmallStrip(
    colour: Color, ink: Color, modifier: Modifier, shadow: Dp, inside: @Composable RowScope.() -> Unit,
) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = colour, contentColor = ink, shadowElevation = shadow) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp).heightIn(min = 30.dp),
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically, content = inside,
        )
    }
}

@Composable
private fun SmallNumber(number: String, caption: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(number, fontSize = 15.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(stringResource(caption), fontSize = 9.sp, lineHeight = 10.sp, maxLines = 1)
    }
}
