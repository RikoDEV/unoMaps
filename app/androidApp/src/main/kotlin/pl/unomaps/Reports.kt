package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject
import uniffi.unomaps_core.CarBrand
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Section
import uniffi.unomaps_core.Spot

// What a node says is around: reported events, fixed cameras and average-speed sections.

val Spot.point: Point get() = Point(at.lat, at.lon)

data class Area(
    val spots: List<Spot> = emptyList(),
    val sections: List<Section> = emptyList(),
    /** Traffic jams reported along a stretch: its two ends. */
    val jams: List<Pair<Point, Point>> = emptyList(),
    /** The day each reported thing was first reported, in days since 1970: a vote is signed with that day's tokens. */
    val days: Map<String, Long> = emptyMap(),
    /** Phones driving around here, roughly, this one among them. */
    val drivers: Int = 0,
    /** The far end of each jam reported along a stretch, by its id. */
    val ends: Map<String, Point> = emptyMap(),
)

private fun JSONArray?.objects() = (0 until (this?.length() ?: 0)).map { this!!.getJSONObject(it) }

private fun JSONObject.number(name: String) = if (isNull(name)) null else optDouble(name).takeIf { !it.isNaN() }

private fun JSONObject.text(name: String) = if (isNull(name)) null else optString(name).ifEmpty { null }

fun parseArea(json: String): Area {
    val o = JSONObject(json)
    val markers = o.optJSONArray("markers").objects()
    val reported = markers.map {
        Spot(
            it.getString("id"), it.getString("kind"), Geo(it.getDouble("lat"), it.getDouble("lon")),
            it.number("bearing"), it.text("road"), it.optBoolean("confirmed"), null,
            brand = it.text("brand")?.let { name -> CarBrand.entries.firstOrNull { b -> b.name.lowercase() == name } },
        )
    }
    val jams = markers.mapNotNull {
        val end = it.optJSONArray("end") ?: return@mapNotNull null
        Point(it.getDouble("lat"), it.getDouble("lon")) to Point(end.getDouble(0), end.getDouble(1))
    }
    val cameras = o.optJSONArray("cameras").objects().map {
        Spot(
            it.getString("id"), if (it.optBoolean("red_light")) "red_light" else "camera",
            Geo(it.getDouble("lat"), it.getDouble("lon")), it.number("bearing"), null,
            // One the authority does not list may be gone, unless drivers have lately seen it.
            !it.optBoolean("doubtful") || it.optInt("reports") > 0,
            it.number("limit")?.toInt()?.toUInt(),
        )
    }
    val sections = o.optJSONArray("sections").objects().map { section ->
        val shape = section.getJSONArray("shape")
        Section(
            section.getString("id"), section.number("limit")?.toInt()?.toUInt(), section.getDouble("length"),
            (0 until shape.length()).map { shape.getJSONArray(it).let { p -> Geo(p.getDouble(0), p.getDouble(1)) } },
        )
    }
    val days = markers.filter { it.has("time") }.associate { it.getString("id") to it.getLong("time") / 86_400 }
    val ends = markers.mapNotNull {
        val end = it.optJSONArray("end") ?: return@mapNotNull null
        it.getString("id") to Point(end.getDouble(0), end.getDouble(1))
    }.toMap()
    return Area(reported + cameras, sections, jams, days, o.optInt("drivers"), ends)
}
