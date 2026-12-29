package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject

/* Saved and recent places. They leave the phone only in the backups the driver makes. */

fun placesToJson(places: List<Place>): String = JSONArray(
    places.map {
        JSONObject().put("name", it.name).put("detail", it.detail).put("lat", it.point.lat).put("lon", it.point.lon)
            .putOpt("hours", it.hours).putOpt("phone", it.phone).putOpt("website", it.website)
            .putOpt("kind", it.kind.ifEmpty { null })
            .putOpt("extras", if (it.extras.isEmpty()) null else JSONObject(it.extras))
    },
).toString()

/** Returns nothing for text it cannot read, so a damaged file never stops the app from starting. */
fun placesFromJson(json: String): List<Place> = runCatching {
    val array = JSONArray(json)
    (0 until array.length()).map { i ->
        val o = array.getJSONObject(i)
        Place(
            name = o.getString("name"),
            detail = o.getString("detail"),
            point = Point(o.getDouble("lat"), o.getDouble("lon")),
            hours = o.optString("hours").ifEmpty { null },
            phone = o.optString("phone").ifEmpty { null },
            website = o.optString("website").ifEmpty { null },
            kind = o.optString("kind"),
            extras = o.optJSONObject("extras")?.let { e -> e.keys().asSequence().associateWith(e::getString) }.orEmpty(),
        )
    }
}.getOrDefault(emptyList())

fun Place.sameSpot(other: Place) = name == other.name && point == other.point

/** Newest first, without repeats, at most `limit` long. */
fun remember(list: List<Place>, place: Place, limit: Int): List<Place> =
    (listOf(place) + list.filterNot { it.sameSpot(place) }).take(limit)

/** The lists a place can be saved to. Home and work hold one each. */
enum class SavedList(val label: Int, val icon: Int, val single: Boolean = false) {
    Home(R.string.list_home, R.drawable.ic_home, single = true),
    Work(R.string.list_work, R.drawable.ic_work, single = true),
    Favourite(R.string.list_favourite, R.drawable.ic_heart),
    WantToGo(R.string.list_want, R.drawable.ic_flag),
    Starred(R.string.list_saved, R.drawable.ic_saved),
}

/** The list a saved place is on; what was saved before there were lists is on the plain one. */
val Place.list: SavedList get() = SavedList.entries.firstOrNull { it.name == extras["list"] } ?: SavedList.Starred

/** `saved` with the place put on `list`, taken off altogether where that is null. */
fun putOnList(saved: List<Place>, place: Place, list: SavedList?, limit: Int = 200): List<Place> {
    val others = saved.filterNot { it.sameSpot(place) || list != null && list.single && it.list == list }
    if (list == null) return others
    return (listOf(place.copy(extras = place.extras + ("list" to list.name))) + others).take(limit)
}
