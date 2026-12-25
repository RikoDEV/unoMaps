package pl.unomaps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.car.app.model.CarIcon
import androidx.car.app.navigation.model.Lane as CarLane
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import kotlin.math.cos
import kotlin.math.sin
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType

// What the car shows of a turn: its templates take a type from a fixed list, and pictures we draw.

/** The car library's name for a manoeuvre. Traffic keeps to the right, so a roundabout is gone round anticlockwise. */
fun maneuverType(type: ManeuverType?, modifier: ManeuverModifier?, exit: Int?): Int {
    val left = modifier == ManeuverModifier.LEFT || modifier == ManeuverModifier.SLIGHT_LEFT ||
        modifier == ManeuverModifier.SHARP_LEFT
    fun side(leftType: Int, rightType: Int) = if (left) leftType else rightType
    return when (type) {
        ManeuverType.ARRIVE -> Maneuver.TYPE_DESTINATION
        ManeuverType.DEPART -> Maneuver.TYPE_DEPART
        ManeuverType.MERGE -> side(Maneuver.TYPE_MERGE_LEFT, Maneuver.TYPE_MERGE_RIGHT)
        ManeuverType.FORK -> side(Maneuver.TYPE_FORK_LEFT, Maneuver.TYPE_FORK_RIGHT)
        ManeuverType.ON_RAMP ->
            side(Maneuver.TYPE_ON_RAMP_NORMAL_LEFT, Maneuver.TYPE_ON_RAMP_NORMAL_RIGHT)
        ManeuverType.OFF_RAMP ->
            side(Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT, Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT)
        ManeuverType.ROUNDABOUT, ManeuverType.ROTARY ->
            if (exit != null && exit > 0) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
            else Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
        ManeuverType.EXIT_ROUNDABOUT, ManeuverType.EXIT_ROTARY -> Maneuver.TYPE_ROUNDABOUT_EXIT_CCW
        else -> when (modifier) {
            ManeuverModifier.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
            ManeuverModifier.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
            ManeuverModifier.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
            ManeuverModifier.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
            ManeuverModifier.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
            ManeuverModifier.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
            ManeuverModifier.U_TURN -> Maneuver.TYPE_U_TURN_LEFT
            else -> Maneuver.TYPE_STRAIGHT
        }
    }
}

/** An arrow of the map's lane data as one of the car's shapes. */
fun laneShape(arrow: String): Int = when (arrow.lowercase().replace('_', ' ')) {
    "left" -> LaneDirection.SHAPE_NORMAL_LEFT
    "right" -> LaneDirection.SHAPE_NORMAL_RIGHT
    "slight left", "merge to left" -> LaneDirection.SHAPE_SLIGHT_LEFT
    "slight right", "merge to right" -> LaneDirection.SHAPE_SLIGHT_RIGHT
    "sharp left" -> LaneDirection.SHAPE_SHARP_LEFT
    "sharp right" -> LaneDirection.SHAPE_SHARP_RIGHT
    "uturn", "u turn", "reverse" -> LaneDirection.SHAPE_U_TURN_LEFT
    "straight", "through" -> LaneDirection.SHAPE_STRAIGHT
    else -> LaneDirection.SHAPE_UNKNOWN
}

fun carLane(lane: Lane): CarLane = CarLane.Builder().apply {
    for (arrow in lane.arrows.ifEmpty { listOf("straight") }) {
        val recommended = lane.good && (lane.arrow == null || lane.arrow == arrow || lane.arrows.size == 1)
        addDirection(LaneDirection.create(laneShape(arrow), recommended))
    }
}.build()

private fun paint(colour: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = colour
    style = Paint.Style.STROKE
    strokeWidth = width
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}

/** An arrow in a square of `size`, standing at `left`: up, then off at `angle` (degrees clockwise). */
private fun Canvas.arrow(left: Float, size: Float, angle: Float, colour: Int) {
    val cx = left + size / 2
    val bend = size * 0.5f
    val length = size * 0.3f
    val radians = Math.toRadians(angle.toDouble())
    val tipX = cx + (sin(radians) * length).toFloat()
    val tipY = bend - (cos(radians) * length).toFloat()
    val line = paint(colour, size * 0.11f)
    drawPath(Path().apply { moveTo(cx, size * 0.88f); lineTo(cx, bend); lineTo(tipX, tipY) }, line)
    val head = size * 0.17f
    for (turn in listOf(-140.0, 140.0)) {
        val to = Math.toRadians(angle + turn)
        drawLine(tipX, tipY, tipX + (sin(to) * head).toFloat(), tipY - (cos(to) * head).toFloat(), line)
    }
}

private fun icon(bitmap: Bitmap) = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()

/** The turn arrow of the phone's banner, for the car's. */
fun turnIcon(angle: Float): CarIcon {
    val bitmap = createBitmap(128, 128)
    Canvas(bitmap).arrow(0f, 128f, angle, Color.WHITE)
    return icon(bitmap)
}

/** The lanes side by side, the ones to take in white and the rest dim. */
fun lanesIcon(lanes: List<Lane>): CarIcon {
    val each = 64f
    val shown = lanes.take(8)
    val bitmap = createBitmap((each * shown.size).toInt().coerceAtLeast(64), each.toInt())
    val canvas = Canvas(bitmap)
    shown.forEachIndexed { i, lane ->
        val arrows = lane.arrows.ifEmpty { listOf("straight") }
        // The arrow to take is drawn last, on top.
        for (arrow in arrows.sortedBy { it == lane.arrow }) {
            val taken = lane.good && (lane.arrow == null || arrow == lane.arrow)
            canvas.arrow(i * each, each, turnAngle(arrow), if (taken) Color.WHITE else 0x66FFFFFF)
        }
    }
    return icon(bitmap)
}
