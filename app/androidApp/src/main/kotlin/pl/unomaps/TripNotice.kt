package pl.unomaps

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.format.DateFormat
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.stadiamaps.ferrostar.core.service.ForegroundNotificationBuilder
import java.util.Date
import kotlin.math.cos
import kotlin.math.sin
import uniffi.ferrostar.ManeuverType
import uniffi.ferrostar.TripState

/** Where the trip stands, in whole metres from where it began. */
data class Journey(
    val gone: Int,
    val total: Int,
    /** The places still to be passed on the way. */
    val stops: List<Int>,
    /** The next toll gate, if one is known. */
    val toll: Int?,
    val vehicle: Vehicle,
    /** Stretches reported jammed. */
    val jams: List<IntRange> = emptyList(),
    /** Where crashes and closures are reported. */
    val trouble: List<Int> = emptyList(),
    /** Seconds the jams ahead add to the router's time. */
    val delay: Int = 0,
    /** The nearest of the trouble ahead, in words. */
    val next: String? = null,
)

/**
 * How far a drive has come and how long it is. A new route starts from where the old one was left, so that the bar does
 * not jump back to the beginning when the driver goes another way.
 */
class TripProgress {
    private var route: Any? = null
    private var length = 0.0
    private var left = 0.0

    /** Driven on the routes before this one: where this one begins along the drive. */
    var before = 0.0
        private set

    fun reset() {
        route = null
        length = 0.0
        left = 0.0
        before = 0.0
    }

    /** `of` is the route now driven, `measure` its length, asked for once a route; returns gone and total. */
    fun update(of: Any, remaining: Double, measure: () -> Double): Pair<Double, Double> {
        if (of !== route) {
            before += (length - left).coerceAtLeast(0.0)
            route = of
            length = maxOf(measure(), remaining)
        }
        left = remaining
        return before + (length - remaining).coerceAtLeast(0.0) to before + length
    }
}

/** The lengths of the pieces the stops cut a drive into; together they are the whole of it. */
fun legs(total: Int, stops: List<Int>): List<Int> =
    (listOf(0) + stops.filter { it in 1 until total }.distinct().sorted() + total).zipWithNext { a, b -> b - a }

private const val ROAD = 0xFF00897B.toInt()
private const val STOP = 0xFFF9A825.toInt()
private const val TOLL = 0xFF78909C.toInt()
private const val TROUBLE = 0xFFD32F2F.toInt()
/** The kinds of report that can stop a drive, not merely concern it. */
val Stoppers = setOf("road_closed", "lane_blocked", "crash")
/** The system shows no more points than this on a progress bar. */
private const val POINTS = 4

/**
 * The ongoing notification that keeps navigation alive in the background. From Android 16 it is a progress notification
 * that may be lifted to the top of the shade and the status bar; earlier it is a plain progress bar.
 */
class TripNotice(context: Context, private val journey: (TripState.Navigating) -> Journey?) :
    ForegroundNotificationBuilder(context) {

    override fun build(tripState: TripState?): Notification {
        val trip = tripState as? TripState.Navigating
        val next = trip?.visualInstruction?.primaryContent
        val away = trip?.progress?.distanceToNextManeuver?.let { formatDistance(it) }
        val builder = NotificationCompat.Builder(context, channelId!!)
            .setSmallIcon(R.drawable.ic_navigation)
            .setContentTitle(listOfNotNull(away, next?.text).joinToString(" · ").ifEmpty { context.getString(R.string.navigating) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(openPendingIntent)
            // Asks for a place in the status bar, with the distance to the turn in it. The system and its user decide.
            .setRequestPromotedOngoing(true)
            // Shown by the car too, when another app is on its screen.
            .extend(CarAppExtender.Builder().build())
            .addAction(0, context.getString(R.string.stop_navigation), stopPendingIntent)
        if (trip == null) return builder.build()

        val drive = journey(trip)
        val seconds = trip.progress.durationRemaining + (drive?.delay ?: 0)
        val arrival = Date(System.currentTimeMillis() + (seconds * 1000).toLong())
        builder.setContentText(
            listOfNotNull(
                formatDuration(seconds),
                formatDistance(trip.progress.distanceRemaining),
                DateFormat.getTimeFormat(context).format(arrival),
                drive?.next,
            ).joinToString(" · "),
        )
        away?.let(builder::setShortCriticalText)
        next?.let {
            val angle = if (it.maneuverType == ManeuverType.ARRIVE) 0f else turnAngle(it.maneuverModifier?.name)
            builder.setLargeIcon(arrow(angle))
        }
        drive?.let { builder.setStyle(style(it)) }
        return builder.build()
    }

    private fun style(journey: Journey): NotificationCompat.ProgressStyle {
        val car = when (journey.vehicle) {
            Vehicle.Motorcycle -> R.drawable.ic_n_motorcycle
            Vehicle.Truck -> R.drawable.ic_n_truck
            Vehicle.Car, Vehicle.Trailer -> R.drawable.ic_n_car
        }
        // Trouble first: there are few places for marks, and it is the news.
        val points = journey.trouble.filter { it > journey.gone }.take(2).map { it to TROUBLE } +
            journey.stops.map { it to STOP } + listOfNotNull(journey.toll?.let { it to TOLL })
        return NotificationCompat.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressSegments(
                pieces(journey.total, journey.stops, journey.jams).map { (metres, jammed) ->
                    NotificationCompat.ProgressStyle.Segment(metres).setColor(if (jammed) TROUBLE else ROAD)
                },
            )
            .setProgressPoints(
                points.filter { it.first in 1 until journey.total }.take(POINTS)
                    .map { (at, colour) -> NotificationCompat.ProgressStyle.Point(at).setColor(colour) },
            )
            .setProgress(journey.gone.coerceIn(0, journey.total))
            .setProgressTrackerIcon(IconCompat.createWithResource(context, car))
            .setProgressEndIcon(IconCompat.createWithResource(context, R.drawable.ic_n_flag))
    }

    /** The banner's arrow, drawn the same way: a road from below that bends by `angle` in the middle. */
    private fun arrow(angle: Float): Bitmap {
        val s = 128f
        val image = Bitmap.createBitmap(s.toInt(), s.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ROAD
            strokeWidth = s * 0.14f
            strokeCap = Paint.Cap.ROUND
        }
        val radians = Math.toRadians(angle.toDouble())
        val x = sin(radians).toFloat()
        val y = -cos(radians).toFloat()
        val middle = s / 2 to s * 0.55f
        val neck = middle.first + x * s * 0.2f to middle.second + y * s * 0.2f
        canvas.drawLine(s / 2, s * 0.91f, middle.first, middle.second, paint)
        canvas.drawLine(middle.first, middle.second, neck.first, neck.second, paint)
        val head = Path().apply {
            moveTo(middle.first + x * s * 0.45f, middle.second + y * s * 0.45f)
            lineTo(neck.first + y * s * 0.2f, neck.second - x * s * 0.2f)
            lineTo(neck.first - y * s * 0.2f, neck.second + x * s * 0.2f)
            close()
        }
        canvas.drawPath(head, paint)
        return image
    }
}
