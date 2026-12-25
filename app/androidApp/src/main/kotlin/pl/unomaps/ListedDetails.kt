package pl.unomaps

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/*
 * The search server knows where a place is and what it is called, but not when it opens. A node has that in the lists
 * the importer makes from OpenStreetMap, and hands out the part for a small area: no name of a place is sent, and no
 * slow public server is waited for.
 */

/** How far apart the same place may stand in the two sources: a building's middle and its mapped door. */
private const val SAME_PLACE_METRES = 75.0

/** Hours, phone, website and the other details taken from the lines that are about each place. */
fun fill(places: List<Place>, listed: List<Listed>): List<Place> {
    val named = listed.groupBy { plain(it.name) }
    return places.map { place ->
        if (place.hours != null) return@map place
        val match = named[plain(place.name)]
            ?.map { it to distanceMetres(place.point, Point(it.lat, it.lon)) }
            ?.filter { it.second <= SAME_PLACE_METRES }
            ?.minByOrNull { it.second }?.first?.place() ?: return@map place
        place.copy(
            hours = match.hours,
            phone = place.phone ?: match.phone,
            website = place.website ?: match.website,
            kind = place.kind?.ifEmpty { null } ?: match.kind,
            detail = place.detail.ifEmpty { match.detail },
            extras = match.extras + place.extras,
        )
    }
}

/** How many places are asked about at once; a node takes no more. */
private const val AT_ONCE = 60

/** The places with what a node's lists say of them. As they were where no node can say. */
suspend fun listedDetails(places: List<Place>): List<Place> {
    // Rounded to some 100 m, and only the places found: not their names, nor where the phone is.
    val at = places.filter { it.hours == null && it.name.isNotBlank() }
        .map { "%.3f,%.3f".format(Locale.ROOT, it.point.lat, it.point.lon) }.distinct().take(AT_ONCE)
    if (at.isEmpty()) return places
    return try {
        val answer = Backend.ask("/v1/listed?at=${at.joinToString(";")}") { throw IOException("no node has lists") }
        withContext(Dispatchers.Default) { fill(places, answer.lineSequence().mapNotNull(::parseListed).toList()) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w("unoMaps", "no listed details", error)
        places
    }
}
