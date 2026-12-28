package pl.unomaps

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONObject

/** Extra fields for the Valhalla route request. */
fun routeOptions(
    language: String, avoidTolls: Boolean, avoidMotorways: Boolean, avoidFerries: Boolean = false, avoidUnpaved: Boolean = false,
    truck: JSONObject? = null,
): String {
    val auto = truck ?: JSONObject()
    // Preferences, not bans: with no other way through, the route still uses them.
    if (avoidTolls) auto.put("use_tolls", 0)
    if (avoidMotorways) auto.put("use_highways", 0)
    if (avoidFerries) auto.put("use_ferry", 0)
    // A ban, but for the roads the drive starts and ends on: see `withUnpaved`.
    if (avoidUnpaved) auto.put("exclude_unpaved", true)
    return JSONObject()
        .put("language", if (language == "pl") "pl-PL" else "en-US")
        .put("units", "kilometers")
        // Without this the server leaves lane guidance out.
        .put("turn_lanes", true)
        .put("alternates", 2)
        .put("costing_options", JSONObject().put(if (truck == null) "auto" else "truck", auto))
        .toString()
}

/**
 * The request `body` for leaving at `now`: told a time, the router goes by the speeds drivers report, where it has them.
 * As type 3, a time that stands still along the way; for one that runs on (type 0) it offers no route but the best.
 */
fun leavingAt(body: String, now: LocalDateTime): String = JSONObject(body)
    .put("date_time", JSONObject().put("type", 3).put("value", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT))))
    .toString()

/** The request `body` with unpaved roads allowed again, or null if it did not keep off them. */
fun withUnpaved(body: String): String? {
    val asked = JSONObject(body)
    val costs = asked.optJSONObject("costing_options") ?: return null
    // Every kind of vehicle is looked at: none may be left out.
    val lifted = costs.keys().asSequence().toList().count { costs.optJSONObject(it)?.remove("exclude_unpaved") != null }
    return if (lifted > 0) asked.toString() else null
}

/** A drive cut off more than six hours ago is over, whatever happened to it. */
fun resumable(savedAt: Long, now: Long): Boolean = now - savedAt in 0..6 * 60 * 60 * 1000L

/** The speed limit in km/h from one Valhalla route annotation, or null if the map does not give one. */
fun speedLimitKmh(annotationJson: String?): Int? {
    val limit = annotationJson?.let { JSONObject(it).optJSONObject("maxspeed") } ?: return null
    val speed = limit.optDouble("speed")
    if (speed.isNaN() || speed <= 0) return null
    return when (limit.optString("unit")) {
        "km/h" -> speed.roundToInt()
        "mph" -> (speed * 1.609344).roundToInt()
        else -> null
    }
}

/** Seconds as "45 min" or "1 h 05 min". */
fun formatDuration(seconds: Double): String {
    val minutes = (seconds / 60).roundToInt().coerceAtLeast(1)
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${(minutes % 60).toString().padStart(2, '0')} min"
}
