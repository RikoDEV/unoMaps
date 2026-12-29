package pl.unomaps

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uniffi.unomaps_core.Spot
import uniffi.unomaps_core.Warning
import uniffi.unomaps_core.categoryOf

/** Guidance banners, with a darker strip under them for lanes. Dark enough for white by day and by night. */
val Banner: Color
    @Composable get() = with(MaterialTheme.colorScheme) {
        if (Rider.on) Color.Black else if (surface.luminance() < 0.5f) primaryContainer else primary
    }
val BannerStrip: Color
    @Composable get() = if (Rider.on) Color(0xFF262626) else lerp(Banner, Color.Black, 0.25f)
val RouteColour: Color get() = if (Rider.on) Color(0xFFE5007D) else Color(0xFF3B2BDB)
val RouteEdge: Color get() = if (Rider.on) Color.Black else Color(0xFF1E1580)

/** Degrees clockwise from straight ahead, for both maneuver modifiers and OpenStreetMap lane directions. */
fun turnAngle(direction: String?): Float = when (direction?.lowercase()?.replace('_', ' ')) {
    "slight right" -> 45f
    "right" -> 90f
    "sharp right" -> 135f
    "slight left" -> -45f
    "left" -> -90f
    "sharp left" -> -135f
    "u turn", "uturn", "reverse" -> 180f
    else -> 0f
}

/** A road coming from below that bends by `angle` in the middle. */
@Composable
fun TurnArrow(angle: Float, colour: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val width = s * 0.14f
        val middle = Offset(s / 2, s * 0.55f)
        val radians = Math.toRadians(angle.toDouble())
        val ahead = Offset(kotlin.math.sin(radians).toFloat(), -kotlin.math.cos(radians).toFloat())
        val side = Offset(-ahead.y, ahead.x)
        val neck = middle + ahead * (s * 0.2f)
        drawLine(colour, Offset(s / 2, s * 0.95f), middle, width, StrokeCap.Round)
        drawLine(colour, middle, neck, width, StrokeCap.Round)
        val head = Path().apply {
            val tip = middle + ahead * (s * 0.45f)
            val left = neck - side * (s * 0.2f)
            val right = neck + side * (s * 0.2f)
            moveTo(tip.x, tip.y)
            lineTo(left.x, left.y)
            lineTo(right.x, right.y)
            close()
        }
        drawPath(head, colour)
    }
}

/** One arrow per lane; the lanes to take are white, the others faded. */
@Composable
fun LaneBar(lanes: List<Lane>, arrow: Dp, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(arrow / 2, Alignment.CenterHorizontally)) {
        lanes.forEach { lane ->
            val direction = lane.arrow ?: lane.arrows.firstOrNull()
            TurnArrow(turnAngle(direction), Color.White.copy(alpha = if (lane.good) 1f else 0.3f), arrow)
        }
    }
}

/** The next turn: arrow over distance on the left, where it leads on the right. */
@Composable
fun TurnBanner(
    angle: Float,
    distance: String,
    road: String,
    note: String?,
    exit: String?,
    lanes: List<Lane>,
    shield: String? = null,
    blueShield: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = Banner, contentColor = Color.White, shadowElevation = 6.dp) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.widthIn(min = 52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    TurnArrow(angle, Color.White, 28.dp)
                    Text(distance, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f)) {
                    // A long name takes two smaller lines rather than losing its end.
                    val long = road.length > 26
                    Text(
                        road,
                        style = if (long) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        lineHeight = if (long) 20.sp else 28.sp,
                        maxLines = if (long) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // What the road sign says: exit, road numbers in the sign's colour, and where it leads.
                    if (exit != null || shield != null || note != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val chip = MaterialTheme.typography.labelMedium
                            exit?.let {
                                Text(
                                    it,
                                    Modifier.border(1.dp, Color.White, MaterialTheme.shapes.extraSmall).padding(horizontal = 4.dp),
                                    style = chip,
                                    maxLines = 1,
                                )
                            }
                            shield?.let {
                                Text(
                                    it,
                                    Modifier
                                        .background(
                                            if (blueShield) Color(0xFF0D47A1) else BannerStrip,
                                            MaterialTheme.shapes.extraSmall,
                                        )
                                        .padding(horizontal = 4.dp),
                                    style = chip,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                            note?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (lanes.isNotEmpty()) {
                LaneBar(lanes, 20.dp, Modifier.fillMaxWidth().background(BannerStrip).padding(4.dp))
            }
        }
    }
}

/** The limit drawn as the road sign drivers already know. */
@Composable
fun LimitSign(limit: Limit, size: Dp) {
    // A limit worked out from the law, with no sign on the map, gets a grey ring and says it is a guess.
    val ring = if (limit.estimated) Color(0xFF8A8F98) else Color(0xFFD32F2F)
    // Text follows the size of the sign, not the reader's font setting, so it always fits inside the ring.
    val text = with(LocalDensity.current) { (size * if (limit.kmh >= 100) 0.32f else 0.4f).toSp() }
    Box(
        Modifier.size(size).background(Color.White, CircleShape).border(size / 10, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (limit.estimated) "≈${limit.kmh}" else "${limit.kmh}",
            color = Color.Black,
            fontSize = text,
            lineHeight = text,
            fontWeight = FontWeight.Black,
        )
    }
}

/** The sign, or in its place our logo while no limit is known. */
@Composable
fun LimitOrLogo(limit: Limit?, size: Dp) {
    if (limit != null) return LimitSign(limit, size)
    // The launcher's picture has wide margins: drawn larger than its place, past them.
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(size * 1.7f))
    }
}

/** Set where the speed capsule lies on another card: there it is sunk darker, so that the two read apart. */
val LocalOnCard = staticCompositionLocalOf { false }

/** The pill as every driving screen, the car's and the floating one have it. */
@Composable
fun SpeedPill(navigator: Navigator, onLook: ((Spot) -> Unit)? = null, onWrongLimit: (() -> Unit)? = null) = SpeedPill(
    navigator.speed, navigator.limit, navigator.colour, navigator.watcher.far, navigator.overtakingBanned, onLook,
    onWrongLimit,
)

/**
 * Limit sign and current speed in one capsule, and on a row under them what is coming, with how far it
 * still is. The whole turns amber, then red.
 */
@Composable
fun SpeedPill(
    speed: Int?, limit: Limit?, colour: SpeedColour, coming: Warning? = null, noOvertaking: Boolean = false,
    onLook: ((Spot) -> Unit)? = null,
    onWrongLimit: (() -> Unit)? = null,
) {
    val onCard = LocalOnCard.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val plain = speedBackground(colour)
    Surface(
        // Half the first row's height, so that alone it is a capsule and with a second row keeps the same corners.
        shape = RoundedCornerShape(25.dp),
        // Amber and red stand out on their own.
        color = if (onCard && colour == SpeedColour.Normal) lerp(plain, Color.Black, if (dark) 0.6f else 0.1f) else plain,
        contentColor = speedContent(colour),
        shadowElevation = if (onCard) 0.dp else 6.dp,
        border = if (onCard) null else mapRim(),
    ) {
        Column(Modifier.padding(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // One tap says the sign on the road reads otherwise.
                val wrong = if (onWrongLimit == null || limit == null) Modifier else Modifier.clip(CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.kind_wrong_limit), onClick = onWrongLimit)
                Box(wrong) { LimitOrLogo(limit, 44.dp) }
                if (noOvertaking) {
                    Image(
                        painterResource(R.drawable.ic_no_overtaking), stringResource(R.string.no_overtaking),
                        Modifier.padding(start = 3.dp).size(44.dp),
                    )
                }
                Column(
                    Modifier.widthIn(min = 46.dp).padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        speed?.toString() ?: "–",
                        fontSize = 22.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Black,
                    )
                    Text("km/h", style = MaterialTheme.typography.labelSmall, lineHeight = 12.sp)
                }
            }
            coming?.let {
                // A tap shows where on the map that is.
                val look = if (onLook == null) Modifier else Modifier.clip(CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.show_on_map)) { onLook(it.spot) }
                Row(
                    look.padding(start = 4.dp, top = 4.dp, end = 10.dp, bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Badge(categoryOf(it.spot.kind), kindGlyph(it.spot.kind), 36.dp)
                    Text(
                        formatDistance(it.distance),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun speedBackground(colour: SpeedColour) = when (colour) {
    SpeedColour.Normal -> MaterialTheme.colorScheme.onMap
    SpeedColour.Amber -> Color(0xFFF9AB00)
    SpeedColour.Red -> Color(0xFFD93025)
}

@Composable
fun speedContent(colour: SpeedColour) = when (colour) {
    SpeedColour.Normal -> MaterialTheme.colorScheme.onSurface
    SpeedColour.Amber -> Color.Black
    SpeedColour.Red -> Color.White
}

/** Our own car, seen from above and pointing up. */
@Composable
fun Car(modifier: Modifier = Modifier, style: MarkerStyle = Marker.style) {
    val paint = Marker.colour
    Canvas(modifier) { drawMarker(style, paint) }
}

/** The car as a picture the map itself can draw. A margin is left, since the arrow reaches a little past its box. */
class CarPainter(private val style: MarkerStyle, private val paint: MarkerColour) : Painter() {
    override val intrinsicSize = Size.Unspecified

    override fun DrawScope.onDraw() {
        inset(size.width * (CAR_ROOM - 1) / CAR_ROOM / 2, size.height * (CAR_ROOM - 1) / CAR_ROOM / 2) {
            drawMarker(style, paint)
        }
    }
}

const val CAR_ROOM = 1.3f
