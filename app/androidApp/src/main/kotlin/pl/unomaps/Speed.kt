package pl.unomaps

import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * What the routing server knows about one stretch of road. `density` is how built up it is, 0 to 15; `street` is
 * whether it has a name, and not only a number.
 */
data class Road(val roadClass: String, val density: Int, val use: String, val lanes: Int = 0, val street: Boolean = false) {
    val fast: Boolean get() = roadClass == "motorway" || roadClass == "trunk"
}

enum class Vehicle { Car, Motorcycle, Trailer, Truck }

/** `doubtful` is an estimate likely enough to show, but not to warn by. */
data class Limit(val kmh: Int, val estimated: Boolean, val doubtful: Boolean = false) {
    /** The limit to hold the driver to: null where it may well be wrong. */
    val sure: Int? get() = kmh.takeUnless { doubtful }
}

/**
 * The legal default where the map has no sign, and only where it is safe to say: many Polish villages look like open
 * road to the map, so anything doubtful stays unknown, and an unknown limit is never warned about.
 *
 * Measured on Polish roads whose limit the map says is the built-up or the open-road one: residential streets are
 * built-up however sparse the roads around them (98 %), others from the density in `builtUp` on (96 %; main ones 90 %).
 * Below that see `perhapsBuiltUp`; an unnamed road is there as likely one as the other.
 */
fun defaultLimit(road: Road): Int? = when {
    road.use == "living_street" -> 20
    road.roadClass == "motorway" -> 140
    !road.fast && builtUp(road) -> 50
    else -> null
}

private fun builtUp(road: Road): Boolean = road.density >= 8 || when (road.roadClass) {
    "residential" -> true
    // Not a driveway or a car park, where a 50 would only look silly.
    "service_other" -> road.use == "service_road" || road.use == "alley"
    // Main roads keep their names, and their 90, a good way out of town.
    "primary" -> road.street && road.density >= 6
    "secondary", "tertiary", "unclassified" -> road.density >= if (road.street) 4 else 6
    else -> false
}

/** A street name on a sparse road: a village three or four times in five, and else open road. */
private fun perhapsBuiltUp(road: Road): Boolean = road.street && when (road.roadClass) {
    "primary" -> road.density >= 2
    "secondary", "tertiary", "unclassified" -> true
    else -> false
}

/** The limit that applies: the sign, else the default, capped for vehicles the law holds to less. */
fun limitFor(signed: Int?, road: Road?, vehicle: Vehicle): Limit? {
    val likely = signed ?: road?.let(::defaultLimit)
    val base = likely ?: if (road != null && perhapsBuiltUp(road)) 50 else return null
    val heavy = vehicle == Vehicle.Trailer || vehicle == Vehicle.Truck
    val held = if (heavy) heavyLimit(base, road?.fast == true) else base
    return Limit(held, estimated = signed == null, doubtful = likely == null)
}

/** What a trailer or truck is held to where the sign says `signed`. */
fun heavyLimit(signed: Int, fast: Boolean): Int = minOf(signed, if (fast || signed >= 120) 80 else 70)

/**
 * Lorries over 3.5 t may not overtake on motorways and expressways with two lanes each way (art. 24 ust. 7a). The map
 * does not say which road is an expressway, so a fast road signed 100 or more counts as one.
 */
fun noOvertaking(weightTonnes: Double, road: Road?, signed: Int?): Boolean =
    weightTonnes > 3.5 && road != null && road.use == "road" && road.lanes == 2 &&
        (road.roadClass == "motorway" || road.roadClass == "trunk" && (signed ?: 0) >= 100)

enum class WarningStyle { Visual, Chime, Voice }

data class SpeedSettings(
    val enabled: Boolean = true,
    /** km/h over the limit, or percent of the limit when `percent` is set. */
    val tolerance: Int = 10,
    val percent: Boolean = false,
    /** Different tolerances in town, outside it and on fast roads; `tolerance` is then the one for town. */
    val separate: Boolean = false,
    val toleranceOutside: Int = 10,
    val toleranceFast: Int = 10,
    val style: WarningStyle = WarningStyle.Chime,
    val vibrate: Boolean = false,
    /** Seconds between repeats; 0 warns once. */
    val repeatSeconds: Int = 0,
    val severe: Boolean = true,
    val announceLimits: Boolean = false,
    val vehicle: Vehicle = Vehicle.Car,
    /** The floating button over other apps, instead of picture-in-picture. */
    val bubble: Boolean = true,
    /** km/h tolerated at cameras and in sections: nothing, unless the driver says otherwise. */
    val cameraTolerance: Int = 0,
) {
    fun toleranceFor(limit: Int, road: Road?): Int {
        val value = when {
            !separate -> tolerance
            road?.fast == true -> toleranceFast
            limit <= 60 -> tolerance
            else -> toleranceOutside
        }
        return if (percent) (limit * value / 100.0).roundToInt() else value
    }

    fun toJson(): String = JSONObject()
        .put("enabled", enabled).put("tolerance", tolerance).put("percent", percent).put("separate", separate)
        .put("outside", toleranceOutside).put("fast", toleranceFast).put("style", style.name).put("vibrate", vibrate)
        .put("repeat", repeatSeconds).put("severe", severe).put("announce", announceLimits).put("vehicle", vehicle.name)
        .put("pill", bubble).put("cameraTolerance", cameraTolerance)
        .toString()

    companion object {
        fun fromJson(json: String?): SpeedSettings {
            val o = JSONObject(json ?: "{}")
            val d = SpeedSettings()
            return SpeedSettings(
                o.optBoolean("enabled", d.enabled), o.optInt("tolerance", d.tolerance), o.optBoolean("percent", d.percent),
                o.optBoolean("separate", d.separate), o.optInt("outside", d.toleranceOutside),
                o.optInt("fast", d.toleranceFast),
                WarningStyle.entries.firstOrNull { it.name == o.optString("style") } ?: d.style,
                o.optBoolean("vibrate", d.vibrate), o.optInt("repeat", d.repeatSeconds), o.optBoolean("severe", d.severe),
                o.optBoolean("announce", d.announceLimits),
                Vehicle.entries.firstOrNull { it.name == o.optString("vehicle") } ?: d.vehicle,
                o.optBoolean("pill", d.bubble),
                o.optInt("cameraTolerance", d.cameraTolerance),
            )
        }
    }
}

/** Amber is over the limit, red is over what the driver chose to tolerate. */
enum class SpeedColour { Normal, Amber, Red }

enum class SpeedAlert { None, Warn, Severe }

data class SpeedStatus(val colour: SpeedColour, val alert: SpeedAlert)

private const val HOLD_MS = 3_000L
private const val SEVERE_OVER = 50

/**
 * Decides what to show and when to sound. A warning needs the speed to stay over for about three seconds, so GPS
 * noise is not heard, and after it the driver has to slow to the limit (or meet a new one) to be warned again,
 * unless they asked for repeats.
 */
class SpeedWarner {
    private var overSince: Long? = null
    private var severeSince: Long? = null
    private var warnedAt: Long? = null
    private var warnedFor: Int? = null
    private var severeFor: Int? = null

    fun update(speed: Int?, limit: Int?, road: Road?, settings: SpeedSettings, now: Long): SpeedStatus {
        if (!settings.enabled || speed == null || limit == null) {
            overSince = null
            severeSince = null
            return SpeedStatus(SpeedColour.Normal, SpeedAlert.None)
        }
        if (speed <= limit || (warnedFor != null && warnedFor != limit)) {
            warnedFor = null
            warnedAt = null
        }
        if (speed <= limit || severeFor != limit) severeFor = null

        val red = speed > limit + settings.toleranceFor(limit, road)
        overSince = if (red) overSince ?: now else null
        severeSince = if (settings.severe && speed >= limit + SEVERE_OVER) severeSince ?: now else null

        var alert = SpeedAlert.None
        val repeatDue = settings.repeatSeconds > 0 && warnedAt?.let { now - it >= settings.repeatSeconds * 1000L } == true
        if (severeSince?.let { now - it >= HOLD_MS } == true && severeFor != limit) {
            alert = SpeedAlert.Severe
            severeFor = limit
            warnedFor = limit
            warnedAt = now
        } else if (overSince?.let { now - it >= HOLD_MS } == true && (warnedFor == null || repeatDue)) {
            alert = SpeedAlert.Warn
            warnedFor = limit
            warnedAt = now
        }
        val colour = when {
            red -> SpeedColour.Red
            speed > limit -> SpeedColour.Amber
            else -> SpeedColour.Normal
        }
        return SpeedStatus(colour, alert)
    }
}
