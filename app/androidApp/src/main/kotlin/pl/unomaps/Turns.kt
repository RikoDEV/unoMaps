package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject

/** One lane at a junction: what its arrows say, and whether it works for this route. */
data class Lane(val arrows: List<String>, val good: Boolean, val arrow: String?)

/** What the route library does not pass on about one manoeuvre. */
data class Turn(
    val point: Point,
    val type: String,
    val modifier: String?,
    val lanes: List<Lane>,
    val motorway: Boolean,
    /** Road numbers and places as on the direction sign. */
    val roads: String?,
    val places: String?,
    val exit: String?,
) {

    /** Blue signs lead to motorways and expressways, green ones to other roads. */
    val blueSign: Boolean get() = motorway || roads?.contains(Regex("\\b[AS]\\d")) == true
}

private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

private fun JSONArray.strings() = (0 until length()).map(::getString)

private fun JSONObject.text(key: String): String? = optString(key).trim().ifEmpty { null }

/** Reads the manoeuvres of every route in a Valhalla answer in OSRM format. */
fun parseTurns(response: String): List<Turn> =
    JSONObject(response).optJSONArray("routes")?.objects().orEmpty().flatMap { route ->
        route.getJSONArray("legs").objects().flatMap { leg ->
            leg.getJSONArray("steps").objects().mapNotNull(::parseTurn)
        }
    }

private fun parseTurn(step: JSONObject): Turn? {
    val manoeuvre = step.getJSONObject("maneuver")
    val type = manoeuvre.getString("type")
    if (type == "depart") return null
    val at = manoeuvre.getJSONArray("location")
    val first = step.getJSONArray("intersections").getJSONObject(0)
    val lanes = first.optJSONArray("lanes")?.objects().orEmpty().map { lane ->
        Lane(
            arrows = lane.optJSONArray("indications")?.strings().orEmpty(),
            good = lane.optBoolean("valid"),
            arrow = lane.text("valid_indication"),
        )
    }
    val sign = step.text("destinations")
    return Turn(
        point = Point(at.getDouble(1), at.getDouble(0)),
        type = type,
        modifier = manoeuvre.text("modifier"),
        lanes = lanes,
        motorway = first.optJSONArray("classes")?.strings()?.contains("motorway") == true,
        roads = sign?.takeIf { ':' in it }?.substringBefore(':')?.trim(),
        places = sign?.substringAfter(':')?.trim(),
        exit = step.text("exits"),
    )
}

/** The turn at a manoeuvre point the route library reports. */
fun turnAt(turns: List<Turn>, point: Point): Turn? =
    turns.minByOrNull { distanceMetres(it.point, point) }?.takeIf { distanceMetres(it.point, point) < 30 }

/** How far ahead lanes are worth showing: early on fast roads, late in town, and earlier the faster one drives. */
fun laneDistance(turn: Turn, speedKmh: Int?): Double =
    if (turn.motorway) 2_000.0 else maxOf(300.0, (speedKmh ?: 0) / 3.6 * 20)

/** Which lanes to take, as a string array and the place in it. */
data class LaneAdvice(val words: Int, val index: Int)

/**
 * "Use the two right lanes", or null when there is nothing to choose or the good lanes are not one block at an edge
 * or in the middle.
 */
fun laneAdvice(lanes: List<Lane>): LaneAdvice? {
    val good = lanes.indices.filter { lanes[it].good }
    val count = good.size
    if (count !in 1..3 || count == lanes.size || good.last() - good.first() != count - 1) return null
    val side = when {
        good.first() == 0 -> R.array.lanes_left
        good.last() == lanes.lastIndex -> R.array.lanes_right
        else -> R.array.lanes_middle
    }
    return LaneAdvice(side, count - 1)
}
