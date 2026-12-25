package pl.unomaps

import kotlin.math.roundToInt
import org.json.JSONObject

/** Extra fields for the Valhalla route request. */
fun routeOptions(language: String, avoidTolls: Boolean, avoidMotorways: Boolean, truck: JSONObject? = null): String {
    val auto = truck ?: JSONObject()
    // Preferences, not bans: with no other way through, the route still uses them.
    if (avoidTolls) auto.put("use_tolls", 0)
    if (avoidMotorways) auto.put("use_highways", 0)
    return JSONObject()
        .put("language", if (language == "pl") "pl-PL" else "en-US")
        .put("units", "kilometers")
        // Without this the server leaves lane guidance out.
        .put("turn_lanes", true)
        // Leaving now: the router then routes by the speeds drivers report, where it has them.
        .put("date_time", JSONObject().put("type", 0))
        .put("alternates", 2)
        .put("costing_options", JSONObject().put(if (truck == null) "auto" else "truck", auto))
        .toString()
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
