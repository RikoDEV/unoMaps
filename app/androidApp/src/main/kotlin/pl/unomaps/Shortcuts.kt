package pl.unomaps

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** What a shortcut held down on the launcher, a `geo:` link or the assistant asks of the app. Driving mode has [EXTRA_DRIVE] of its own. */
sealed interface Ask {
    data object Search : Ask
    data object Fuel : Ask
    data class Go(val place: Place) : Ask
    data class Find(val words: String) : Ask
}

/** The names `res/xml/shortcuts.xml` uses too. */
private const val ASK = "ask"
private const val SEARCH = "search"
private const val FUEL = "fuel"
private const val GO = "go"

/** How many saved places are offered, after the three that are always there: a launcher shows four or five. */
private const val PLACES = 2

fun askedFor(intent: Intent?): Ask? = when (intent?.getStringExtra(ASK)) {
    SEARCH -> Ask.Search
    FUEL -> Ask.Fuel
    GO -> {
        val lat = intent.getDoubleExtra("lat", Double.NaN)
        val lon = intent.getDoubleExtra("lon", Double.NaN)
        if (lat in -90.0..90.0 && lon in -180.0..180.0) {
            Ask.Go(Place(intent.getStringExtra("name").orEmpty(), intent.getStringExtra("detail").orEmpty(), Point(lat, lon)))
        } else {
            null
        }
    }
    else -> askedByLink(intent)
}

/** A `geo:` link: a place on the map, or words to search for. */
private fun askedByLink(intent: Intent?): Ask? {
    val (point, words) = geoRequest(intent?.data?.takeIf { it.scheme == "geo" }?.schemeSpecificPart ?: return null)
    return if (point != null) Ask.Go(Place(words.orEmpty(), "", point)) else words?.let(Ask::Find)
}

/** So that turning the phone or coming back later does not do it again. */
fun answered(intent: Intent) {
    intent.removeExtra(ASK)
    if (intent.data?.scheme in listOf("geo", "geo.action")) intent.data = null
}

/** The latest saved places, one hold on the app's icon away. Their names are then shown by the launcher. */
fun publishShortcuts(context: Context, saved: List<Place>) {
    val shortcuts = saved.filter { it.name.isNotBlank() }.take(PLACES).mapIndexed { rank, place ->
        val go = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .putExtra(ASK, GO)
            .putExtra("name", place.name)
            .putExtra("detail", place.detail)
            .putExtra("lat", place.point.lat)
            .putExtra("lon", place.point.lon)
        ShortcutInfoCompat.Builder(context, "place:${place.point.lat},${place.point.lon}")
            .setShortLabel(place.name)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_shortcut_place))
            .setRank(rank)
            .setIntent(go)
            .build()
    }
    try {
        ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
    } catch (refused: IllegalStateException) {
        Log.w("unoMaps", "shortcuts not set", refused)
    } catch (tooMany: IllegalArgumentException) {
        Log.w("unoMaps", "shortcuts not set", tooMany)
    }
}
