package pl.unomaps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.createBitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import uniffi.ferrostar.ManeuverModifier
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.VisualInstructionContent

/*
 * The picture of a manoeuvre, the same in the banner, the small window, the notification and the car: the road driven
 * in the full colour, the roads passed by faded.
 */

sealed interface Junction {
    /** A road that bends by `angle`, degrees clockwise from straight ahead. */
    data class Turn(val angle: Float) : Junction

    data object UTurn : Junction

    /** `travel` is how far round, anticlockwise from where the road comes in: 180 leaves straight ahead. */
    data class Roundabout(val travel: Float) : Junction

    /** Two ways part, and one of them is to be taken. */
    data class Fork(val angle: Float) : Junction

    /** A slip road leaves a road that goes on. */
    data class OffRamp(val right: Boolean) : Junction

    /** Joining another road, moving over to the left or the right. */
    data class Merge(val right: Boolean) : Junction

    /** The road ends in another: one way of the two. */
    data class End(val right: Boolean) : Junction

    data object Arrive : Junction
}

/** `degrees` is the router's for a roundabout's exit: 180 straight on, less to the right, more to the left. */
fun junction(type: ManeuverType?, modifier: ManeuverModifier?, degrees: Int?): Junction {
    val angle = turnAngle(modifier?.name)
    val right = angle > 0
    return when (type) {
        ManeuverType.ARRIVE -> Junction.Arrive
        ManeuverType.ROUNDABOUT, ManeuverType.ROTARY, ManeuverType.EXIT_ROUNDABOUT, ManeuverType.EXIT_ROTARY,
        ManeuverType.ROUNDABOUT_TURN,
        -> Junction.Roundabout((degrees?.toFloat() ?: (180f - angle)).coerceIn(20f, 340f))
        ManeuverType.FORK -> Junction.Fork(angle)
        ManeuverType.OFF_RAMP -> Junction.OffRamp(right)
        ManeuverType.MERGE -> Junction.Merge(right)
        ManeuverType.END_OF_ROAD -> Junction.End(right)
        else -> if (angle == 180f) Junction.UTurn else Junction.Turn(angle)
    }
}

fun junction(shown: VisualInstructionContent): Junction =
    junction(shown.maneuverType, shown.maneuverModifier, shown.roundaboutExitDegrees?.toInt())

private const val FADED = 0x59

/** Draws `junction` in a square of `size` whose corner is at `left`. */
fun Canvas.junction(junction: Junction, left: Float, size: Float, colour: Int) {
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colour
        style = Paint.Style.STROKE
        strokeWidth = size * 0.13f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val faded = Paint(line).apply { alpha = FADED * (colour ushr 24) / 0xFF }
    val solid = Paint(line).apply { style = Paint.Style.FILL }

    fun x(part: Float) = left + part * size
    fun y(part: Float) = part * size
    fun path(build: Path.() -> Unit) = Path().apply(build)
    fun Path.from(px: Float, py: Float) = moveTo(x(px), y(py))
    fun Path.to(px: Float, py: Float) = lineTo(x(px), y(py))
    fun Path.bend(cx: Float, cy: Float, px: Float, py: Float) = quadTo(x(cx), y(cy), x(px), y(py))

    /** An arrow head with its tip at (px, py), pointing `angle` degrees clockwise from up. */
    fun head(px: Float, py: Float, angle: Float) {
        val radians = Math.toRadians(angle.toDouble())
        val dx = sin(radians).toFloat()
        val dy = -cos(radians).toFloat()
        val bx = px - dx * 0.22f
        val by = py - dy * 0.22f
        drawPath(
            path {
                from(px, py)
                to(bx - dy * 0.2f, by + dx * 0.2f)
                to(bx + dy * 0.2f, by - dx * 0.2f)
                close()
            },
            solid,
        )
    }

    /** From (px, py) on by `length` at `angle`, with a head at the end. */
    fun Path.arrow(px: Float, py: Float, angle: Float, length: Float) {
        val radians = Math.toRadians(angle.toDouble())
        val dx = sin(radians).toFloat()
        val dy = -cos(radians).toFloat()
        // The line stops inside the head, so its round end does not blunt the tip.
        to(px + dx * (length - 0.16f), py + dy * (length - 0.16f))
        head(px + dx * length, py + dy * length, angle)
    }

    when (junction) {
        is Junction.Turn -> if (abs(junction.angle) > 100f) {
            // Back on itself: the road stands to one side, to leave the arrow room beside it.
            val side = if (junction.angle > 0) 1f else -1f
            val stem = 0.5f - side * 0.2f
            drawPath(
                path {
                    from(stem, 0.93f)
                    to(stem, 0.34f)
                    bend(stem, 0.14f, stem + side * 0.13f, 0.25f)
                    arrow(stem + side * 0.13f, 0.25f, junction.angle, 0.5f)
                },
                line,
            )
        } else drawPath(
            path {
                from(0.5f, 0.93f)
                if (junction.angle == 0f) arrow(0.5f, 0.93f, 0f, 0.88f) else {
                    val radians = Math.toRadians(junction.angle.toDouble())
                    to(0.5f, 0.66f)
                    val nx = 0.5f + sin(radians).toFloat() * 0.16f
                    val ny = 0.48f - cos(radians).toFloat() * 0.16f
                    bend(0.5f, 0.48f, nx, ny)
                    arrow(0.5f, 0.48f, junction.angle, 0.46f)
                }
            },
            line,
        )

        Junction.UTurn -> drawPath(
            path {
                from(0.72f, 0.93f)
                to(0.72f, 0.4f)
                bend(0.72f, 0.14f, 0.5f, 0.14f)
                bend(0.28f, 0.14f, 0.28f, 0.4f)
                arrow(0.28f, 0.4f, 180f, 0.44f)
            },
            line,
        )

        is Junction.Roundabout -> {
            val radius = 0.19f
            // Drawn no further round than leaves the way out clear of the way in.
            val travel = junction.travel.coerceAtMost(305f)
            val ring = RectF(x(0.5f - radius), y(0.5f - radius), x(0.5f + radius), y(0.5f + radius))
            drawArc(ring, 90f - travel, travel - 360f, false, faded)
            // Anticlockwise from the bottom, where the road comes in.
            val out = 180f - travel
            val radians = Math.toRadians(out.toDouble())
            val ex = 0.5f + sin(radians).toFloat() * radius
            val ey = 0.5f - cos(radians).toFloat() * radius
            drawPath(
                path {
                    from(0.5f, 0.95f)
                    to(0.5f, 0.5f + radius)
                    arcTo(ring, 90f, -travel)
                    arrow(ex, ey, out, 0.31f)
                },
                line,
            )
        }

        is Junction.Fork -> {
            val taken = if (junction.angle > 0) 40f else if (junction.angle < 0) -40f else 0f
            val other = if (taken > 0) -40f else 40f
            drawPath(
                path {
                    from(0.5f, 0.58f)
                    bend(0.5f, 0.45f, 0.5f + sin(Math.toRadians(other.toDouble())).toFloat() * 0.45f, 0.16f)
                },
                faded,
            )
            drawPath(
                path {
                    from(0.5f, 0.93f)
                    to(0.5f, 0.58f)
                    if (taken == 0f) arrow(0.5f, 0.58f, 0f, 0.53f) else {
                        val side = if (taken > 0) 1f else -1f
                        bend(0.5f, 0.45f, 0.5f + side * 0.14f, 0.34f)
                        arrow(0.5f + side * 0.14f, 0.34f, taken, 0.34f)
                    }
                },
                line,
            )
        }

        is Junction.OffRamp -> {
            val side = if (junction.right) 1f else -1f
            drawPath(path { from(0.5f - side * 0.12f, 0.93f); to(0.5f - side * 0.12f, 0.08f) }, faded)
            drawPath(
                path {
                    from(0.5f - side * 0.12f, 0.93f)
                    to(0.5f - side * 0.12f, 0.68f)
                    bend(0.5f - side * 0.12f, 0.52f, 0.5f + side * 0.08f, 0.4f)
                    arrow(0.5f + side * 0.08f, 0.4f, side * 45f, 0.4f)
                },
                line,
            )
        }

        is Junction.Merge -> {
            // Moving over to one side means coming from the other.
            val side = if (junction.right) -1f else 1f
            drawPath(path { from(0.5f - side * 0.1f, 0.93f); to(0.5f - side * 0.1f, 0.5f) }, faded)
            drawPath(
                path {
                    from(0.5f + side * 0.22f, 0.93f)
                    to(0.5f + side * 0.22f, 0.76f)
                    bend(0.5f + side * 0.22f, 0.62f, 0.5f + side * 0.06f, 0.54f)
                    bend(0.5f - side * 0.1f, 0.46f, 0.5f - side * 0.1f, 0.34f)
                    arrow(0.5f - side * 0.1f, 0.34f, 0f, 0.29f)
                },
                line,
            )
        }

        is Junction.End -> {
            val side = if (junction.right) 1f else -1f
            drawPath(path { from(0.5f, 0.34f); to(0.5f - side * 0.4f, 0.34f) }, faded)
            drawPath(
                path {
                    from(0.5f, 0.93f)
                    to(0.5f, 0.52f)
                    bend(0.5f, 0.34f, 0.5f + side * 0.18f, 0.34f)
                    arrow(0.5f + side * 0.18f, 0.34f, side * 90f, 0.3f)
                },
                line,
            )
        }

        Junction.Arrive -> drawPath(
            path {
                fillType = Path.FillType.EVEN_ODD
                from(0.5f, 0.94f)
                cubicTo(x(0.26f), y(0.66f), x(0.18f), y(0.52f), x(0.18f), y(0.38f))
                arcTo(RectF(x(0.18f), y(0.06f), x(0.82f), y(0.7f)), 180f, 180f)
                cubicTo(x(0.82f), y(0.52f), x(0.74f), y(0.66f), x(0.5f), y(0.94f))
                close()
                addCircle(x(0.5f), y(0.38f), size * 0.12f, Path.Direction.CW)
            },
            solid,
        )
    }
}

fun junctionBitmap(junction: Junction, side: Int, colour: Int): Bitmap =
    createBitmap(side, side).also { Canvas(it).junction(junction, 0f, side.toFloat(), colour) }

@Composable
fun JunctionIcon(junction: Junction, colour: Color, size: Dp) {
    ComposeCanvas(Modifier.size(size)) {
        drawIntoCanvas { it.nativeCanvas.junction(junction, 0f, this.size.minDimension, colour.toArgb()) }
    }
}
