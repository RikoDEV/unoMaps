package pl.unomaps

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale

/*
 * The markers for the driver's own position, seen from above and pointing up. Each is drawn in a box 1.7 times as tall
 * as it is wide, with the position at its middle.
 */

private val SHADOW = Color(0x33000000)
private val TYRE = Color(0xFF22252A)

internal fun DrawScope.drawMarker(style: MarkerStyle, paint: MarkerColour) {
    when (style) {
        MarkerStyle.Arrow -> arrow(paint)
        MarkerStyle.Car -> car(paint)
        MarkerStyle.Suv -> suv(paint)
        // Finer than the cars, so drawn larger to read as well as they do.
        MarkerStyle.Santa -> scale(1.25f) { santa() }
    }
}

/** A rounded block, placed and sized as shares of the box. */
private fun DrawScope.block(x: Float, y: Float, width: Float, height: Float, colour: Color, round: Float) =
    drawRoundRect(
        colour, Offset(size.width * x, size.height * y), Size(size.width * width, size.height * height),
        CornerRadius(size.width * round),
    )

/** A dot, placed as shares of the box and sized as a share of its width. */
private fun DrawScope.dot(x: Float, y: Float, radius: Float, colour: Color) =
    drawCircle(colour, size.width * radius, Offset(size.width * x, size.height * y))

private fun DrawScope.line(x: Float, y: Float, toX: Float, toY: Float, width: Float, colour: Color) =
    drawLine(
        colour, Offset(size.width * x, size.height * y), Offset(size.width * toX, size.height * toY),
        size.width * width, StrokeCap.Round,
    )

/**
 * A solid arrow on a round base that stands clear of a light map as well as a dark one. The base takes the chosen
 * colour and the arrow is white on it, or blue on the white one.
 */
private fun DrawScope.arrow(paint: MarkerColour) {
    val w = size.width
    val middle = Offset(w * 0.5f, size.height * 0.5f)
    val white = paint == MarkerColour.White
    val shadow = middle + Offset(0f, w * 0.04f)
    drawCircle(
        Brush.radialGradient(0.72f to Color(0x59000000), 1f to Color.Transparent, center = shadow, radius = w * 0.66f),
        w * 0.66f, shadow,
    )
    // The white ring sets a coloured base off the map; the white base needs a grey edge instead.
    drawCircle(if (white) Color(0xFFDADCE0) else Color.White, w * 0.57f, middle)
    drawCircle(paint.body, w * if (white) 0.545f else 0.49f, middle)
    val shape = Path().apply {
        moveTo(middle.x, middle.y - w * 0.32f)
        lineTo(middle.x + w * 0.26f, middle.y + w * 0.27f)
        lineTo(middle.x, middle.y + w * 0.13f)
        lineTo(middle.x - w * 0.26f, middle.y + w * 0.27f)
        close()
    }
    val ink = if (white) Color(0xFF1A73E8) else Color.White
    drawPath(shape, ink)
    // Takes the sharpness off the corners.
    drawPath(shape, ink, style = Stroke(w * 0.07f, join = StrokeJoin.Round))
}

private fun lamps(paint: MarkerColour) = if (paint == MarkerColour.Red) Color(0xFF7F1D1D) else Color(0xFFD93025)

private fun DrawScope.car(paint: MarkerColour) {
    block(0.02f, 0.03f, 0.96f, 0.97f, SHADOW, 0.34f)
    // Wheels, body, windscreen, roof, rear window and lights.
    for (y in listOf(0.16f, 0.66f)) {
        block(0.0f, y, 0.16f, 0.18f, TYRE, 0.06f)
        block(0.84f, y, 0.16f, 0.18f, TYRE, 0.06f)
    }
    block(0.07f, 0.0f, 0.86f, 0.96f, paint.body, 0.32f)
    block(0.17f, 0.25f, 0.66f, 0.18f, paint.trim, 0.16f)
    block(0.19f, 0.46f, 0.62f, 0.24f, Color(0x1F000000), 0.12f)
    block(0.19f, 0.73f, 0.62f, 0.10f, paint.trim, 0.08f)
    val lamp = lamps(paint)
    block(0.17f, 0.90f, 0.18f, 0.035f, lamp, 0.03f)
    block(0.65f, 0.90f, 0.18f, 0.035f, lamp, 0.03f)
}

/** Wider and squarer than the car, with a long roof, its rails, and the spare wheel on the back. */
private fun DrawScope.suv(paint: MarkerColour) {
    block(-0.02f, 0.03f, 1.04f, 0.98f, SHADOW, 0.24f)
    for (y in listOf(0.11f, 0.66f)) {
        block(-0.06f, y, 0.18f, 0.22f, TYRE, 0.05f)
        block(0.88f, y, 0.18f, 0.22f, TYRE, 0.05f)
    }
    // Mirrors.
    block(-0.07f, 0.27f, 0.14f, 0.04f, paint.body, 0.04f)
    block(0.93f, 0.27f, 0.14f, 0.04f, paint.body, 0.04f)
    block(0.01f, 0.0f, 0.98f, 0.93f, paint.body, 0.22f)
    // Ridges on the bonnet.
    line(0.27f, 0.05f, 0.29f, 0.19f, 0.035f, Color(0x26000000))
    line(0.73f, 0.05f, 0.71f, 0.19f, 0.035f, Color(0x26000000))
    block(0.11f, 0.23f, 0.78f, 0.15f, paint.trim, 0.09f)
    block(0.11f, 0.40f, 0.78f, 0.43f, Color(0x1F000000), 0.09f)
    // Roof rails and the bars across them.
    for (y in listOf(0.48f, 0.70f)) line(0.18f, y, 0.82f, y, 0.05f, Color(0xFF5F6368))
    line(0.17f, 0.42f, 0.17f, 0.80f, 0.07f, TYRE)
    line(0.83f, 0.42f, 0.83f, 0.80f, 0.07f, TYRE)
    block(0.15f, 0.84f, 0.70f, 0.055f, paint.trim, 0.04f)
    block(0.06f, 0.89f, 0.16f, 0.035f, lamps(paint), 0.03f)
    block(0.78f, 0.89f, 0.16f, 0.035f, lamps(paint), 0.03f)
    block(0.33f, 0.89f, 0.34f, 0.11f, TYRE, 0.11f)
    block(0.43f, 0.925f, 0.14f, 0.04f, Color(0xFF9AA0A6), 0.04f)
}

/** Santa in the sleigh, the sack of presents behind and two reindeer pulling. */
private fun DrawScope.santa() {
    val red = Color(0xFFC5221F)
    val gold = Color(0xFFF9AB00)
    val fur = Color(0xFF8D5A34)
    val antler = Color(0xFF5B3A21)
    block(0.08f, 0.47f, 0.94f, 0.53f, SHADOW, 0.3f)
    // Reins, from each reindeer back to Santa.
    for (x in listOf(0.22f, 0.78f)) line(x, 0.24f, 0.5f, 0.60f, 0.035f, antler)
    for (x in listOf(0.22f, 0.78f)) {
        for (side in listOf(-1f, 1f)) {
            line(x, 0.085f, x + side * 0.17f, 0.02f, 0.05f, antler)
            line(x + side * 0.10f, 0.047f, x + side * 0.09f, 0.0f, 0.04f, antler)
            // Legs.
            line(x + side * 0.09f, 0.19f, x + side * 0.20f, 0.16f, 0.06f, antler)
            line(x + side * 0.09f, 0.30f, x + side * 0.19f, 0.34f, 0.06f, antler)
        }
        block(x - 0.13f, 0.15f, 0.26f, 0.20f, fur, 0.13f)
        dot(x, 0.115f, 0.10f, fur)
        dot(x, 0.075f, 0.045f, TYRE)
        dot(x, 0.345f, 0.04f, Color.White)
        line(x - 0.11f, 0.185f, x + 0.11f, 0.185f, 0.045f, red)
    }
    // Runners, curled up at the front.
    for (x in listOf(0.03f, 0.97f)) {
        val inward = if (x < 0.5f) 0.16f else -0.16f
        line(x, 0.50f, x, 0.96f, 0.07f, gold)
        line(x, 0.50f, x + inward, 0.45f, 0.07f, gold)
    }
    block(0.09f, 0.47f, 0.82f, 0.50f, gold, 0.3f)
    block(0.13f, 0.49f, 0.74f, 0.46f, Color(0xFF7F1411), 0.27f)
    // The sack, and presents in it.
    dot(0.5f, 0.84f, 0.30f, Color(0xFF7A5230))
    block(0.27f, 0.79f, 0.22f, 0.11f, Color(0xFF188038), 0.04f)
    line(0.38f, 0.79f, 0.38f, 0.90f, 0.035f, gold)
    block(0.54f, 0.82f, 0.19f, 0.10f, Color(0xFF1A73E8), 0.04f)
    line(0.54f, 0.87f, 0.73f, 0.87f, 0.035f, Color.White)
    // Santa: shoulders and mittens, then the beard ahead of the face, and the hat falling back from it.
    block(0.19f, 0.60f, 0.62f, 0.18f, Color(0xFFEA4335), 0.17f)
    dot(0.22f, 0.615f, 0.085f, TYRE)
    dot(0.78f, 0.615f, 0.085f, TYRE)
    dot(0.5f, 0.595f, 0.20f, Color.White)
    dot(0.5f, 0.645f, 0.165f, Color(0xFFF3C7A6))
    val hat = Path().apply {
        moveTo(size.width * 0.31f, size.height * 0.655f)
        lineTo(size.width * 0.69f, size.height * 0.655f)
        lineTo(size.width * 0.76f, size.height * 0.77f)
        close()
    }
    drawPath(hat, Color(0xFFD93025))
    line(0.33f, 0.655f, 0.67f, 0.655f, 0.10f, Color.White)
    dot(0.76f, 0.772f, 0.085f, Color.White)
}
